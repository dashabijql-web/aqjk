package com.xkjt.aqjk.auth;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.session.SessionDestroyedEvent;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.web.authentication.session.SessionAuthenticationException;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;

/**
 * 个人账号并发登录与记住我名额治理（改版计划第三阶段"开矿上个人账号之前"3 条）：
 * <ol>
 * <li><b>满额挤人策略</b>：不再按 Spring 默认的 {@code lastRequest} 随机挤人（大屏 10 秒轮询会让所有开着的浏览器最近请求时间几乎相同），
 *     而是<b>先挤超过 60 秒无请求的会话（已关闭的浏览器）</b>，再按<b>最早登录时间</b>挤掉最早的一处。</li>
 * <li><b>同浏览器多标签页记住我只占一处</b>：记录 {@code series → sessionId}；同一 {@code series} 并发或续登录时，
 *     平滑接管原 {@code series} 占用的那一个名额，不会把另一台电脑挤下线。</li>
 * <li><b>被挤下线同步撤销记住我</b>：会话被挤掉时，同步从 {@code persistent_logins} 删掉它绑定的 {@code series}，
 *     避免关着的电脑重新打开时靠记住我复活反挤别人。若删库失败则保留原状态并记错，不破坏一致性。</li>
 * </ol>
 */
public class SessionOccupancy implements SessionAuthenticationStrategy {

    private static final Logger log = LoggerFactory.getLogger(SessionOccupancy.class);

    /** 超过该毫秒数未收到任何 HTTP 请求（含轮询）视为浏览器已关闭/失联，满额时优先挤掉。 */
    public static final long INACTIVE_THRESHOLD_MS = 60_000L;

    static final class Slot {
        final String sessionId;
        final String username;
        final long loginAt;
        volatile long lastSeenAt;
        volatile String series;

        Slot(String sessionId, String username, long now, String series) {
            this.sessionId = sessionId;
            this.username = username;
            this.loginAt = now;
            this.lastSeenAt = now;
            this.series = series;
        }
    }

    private final SessionRegistry registry;
    private final RememberMeTokens tokens;
    private final Clock clock;
    private final ConcurrentHashMap<String, Slot> slots = new ConcurrentHashMap<>();
    /** 按用户名串行化名额检查与挤人操作，避免同一账号两处同时登录竞态。 */
    private final Object[] userLocks = new Object[32];

    public SessionOccupancy(SessionRegistry registry, RememberMeTokens tokens) {
        this(registry, tokens, Clock.systemUTC());
    }

    SessionOccupancy(SessionRegistry registry, RememberMeTokens tokens, Clock clock) {
        this.registry = registry;
        this.tokens = tokens;
        this.clock = clock;
        for (int i = 0; i < userLocks.length; i++) userLocks[i] = new Object();
    }

    private Object lockFor(String username) {
        return userLocks[Math.floorMod(username.hashCode(), userLocks.length)];
    }

    /** 表单登录时由 Spring Security 会话策略链调用（此时 ChangeSessionId 已完成）。 */
    @Override
    public void onAuthentication(Authentication auth, HttpServletRequest req, HttpServletResponse res)
            throws SessionAuthenticationException {
        if (!(auth.getPrincipal() instanceof AqjkUser u)) return;
        HttpSession session = req.getSession(true);
        String sid = session.getId();
        String series = attrSeries(req);
        admit(u, auth.getPrincipal(), sid, series, false);
    }

    /**
     * 记住我自动登录完成后由 {@link SessionGuardFilter} 调用：
     * 同一 series 多标签页并发续登录时复用原名额；否则纳入名额计数并登记进 SessionRegistry。
     */
    public void onRememberMeLogin(Authentication auth, HttpServletRequest req) {
        if (!(auth.getPrincipal() instanceof AqjkUser u)) return;
        HttpSession session = req.getSession(false);
        if (session == null) return;
        String sid = session.getId();
        if (slots.containsKey(sid)) return;
        String series = attrSeries(req);
        admit(u, auth.getPrincipal(), sid, series, true);
    }

    /** 表单登录成功后，{@link AqjkRememberMeServices} 生成新 series，绑定到当前会话。 */
    public void bindSeries(String sessionId, String series) {
        if (sessionId == null || series == null) return;
        Slot slot = slots.get(sessionId);
        if (slot != null) slot.series = series;
        tokens.bindSession(series, sessionId);
    }

    /** 每次请求刷新该会话的"最近在线时刻"（含 10 秒轮询），用于区分开着的浏览器与已关闭的浏览器。 */
    public void touch(String sessionId, long nowMs) {
        if (sessionId == null) return;
        Slot slot = slots.get(sessionId);
        if (slot != null) slot.lastSeenAt = nowMs;
    }

    /** 测试用：手动回拨某会话的最近活跃时间或登录时间。 */
    void setTimingForTest(String sessionId, long loginAt, long lastSeenAt) {
        Slot old = slots.get(sessionId);
        if (old != null) {
            Slot updated = new Slot(old.sessionId, old.username, loginAt, old.series);
            updated.lastSeenAt = lastSeenAt;
            slots.put(sessionId, updated);
        }
    }

    @EventListener
    public void onSessionDestroyed(SessionDestroyedEvent event) {
        slots.remove(event.getId());
    }

    private void admit(AqjkUser u, Object principal, String newSid, String series, boolean registerInRegistry) {
        long now = clock.millis();
        synchronized (lockFor(u.username())) {
            List<SessionInformation> active = new ArrayList<>(registry.getAllSessions(principal, false));
            // 清理已不在 registry 中的陈旧内存槽位
            slots.values().removeIf(s -> s.username.equals(u.username())
                    && !s.sessionId.equals(newSid)
                    && active.stream().noneMatch(si -> si.getSessionId().equals(s.sessionId)));

            // 若当前会话已登记，只更新绑定关系
            if (active.stream().anyMatch(si -> si.getSessionId().equals(newSid))) {
                Slot slot = slots.computeIfAbsent(newSid, id -> new Slot(id, u.username(), now, series));
                slot.lastSeenAt = now;
                if (series != null) {
                    slot.series = series;
                    tokens.bindSession(series, newSid);
                }
                return;
            }

            // 规则 2：同一 series 多标签页记住我续登录 → 替换该 series 原会话，不占跨设备名额、不吊销该 series
            if (series != null) {
                List<SessionInformation> sameSeries = active.stream()
                        .filter(si -> {
                            Slot s = slots.get(si.getSessionId());
                            return s != null && series.equals(s.series);
                        })
                        .toList();
                if (!sameSeries.isEmpty()) {
                    long preservedLoginAt = sameSeries.stream()
                            .map(si -> slots.get(si.getSessionId()))
                            .filter(s -> s != null)
                            .mapToLong(s -> s.loginAt)
                            .min()
                            .orElse(now);
                    for (SessionInformation si : sameSeries) {
                        registry.removeSessionInformation(si.getSessionId());
                        slots.remove(si.getSessionId());
                        active.remove(si);
                    }
                    Slot replacement = new Slot(newSid, u.username(), preservedLoginAt, series);
                    replacement.lastSeenAt = now;
                    slots.put(newSid, replacement);
                    if (registerInRegistry) registry.registerNewSession(newSid, principal);
                    tokens.bindSession(series, newSid);
                    return;
                }
            }

            // 规则 1 + 规则 3：达到或超出并发上限，按"超过 60 秒无请求优先 → 最早登录时间优先"挑出待挤会话
            int max = Math.max(1, u.maxSessions());
            int needEvict = active.size() - (max - 1);
            if (needEvict > 0) {
                List<SessionInformation> ordered = sortForEviction(active, now);
                for (int i = 0; i < needEvict && i < ordered.size(); i++) {
                    SessionInformation victim = ordered.get(i);
                    String victimId = victim.getSessionId();
                    Slot victimSlot = slots.get(victimId);
                    String victimSeries = victimSlot != null ? victimSlot.series : null;
                    // 先撤销该被挤设备的记住我令牌，写库失败则保留原名额避免状态分裂
                    try {
                        if (victimSeries != null) tokens.delete(victimSeries);
                        tokens.deleteBySession(victimId);
                    } catch (RuntimeException e) {
                        log.error("挤掉会话 {} 撤销记住我令牌失败，放弃挤人以保留旧状态", victimId, e);
                        throw new SessionAuthenticationException("释放并发登录名额失败，请稍后重试");
                    }
                    victim.expireNow();
                    slots.remove(victimId);
                }
            }

            Slot fresh = new Slot(newSid, u.username(), now, series);
            slots.put(newSid, fresh);
            if (registerInRegistry) registry.registerNewSession(newSid, principal);
            if (series != null) tokens.bindSession(series, newSid);
        }
    }

    /**
     * 挤人排序：
     * 1. 距上次收到请求超过 60 秒（疑似已关闭的浏览器）排在最前；
     * 2. 同组内按登录时间（loginAt）最早的优先挤掉。
     */
    List<SessionInformation> sortForEviction(List<SessionInformation> active, long now) {
        List<SessionInformation> list = new ArrayList<>(active);
        list.sort(Comparator
                .comparing((SessionInformation si) -> !isInactive(si, now))
                .thenComparingLong(si -> loginAtOf(si))
                .thenComparing(SessionInformation::getSessionId));
        return list;
    }

    private boolean isInactive(SessionInformation si, long now) {
        Slot s = slots.get(si.getSessionId());
        long seen = s != null ? s.lastSeenAt : si.getLastRequest().getTime();
        return now - seen > INACTIVE_THRESHOLD_MS;
    }

    private long loginAtOf(SessionInformation si) {
        Slot s = slots.get(si.getSessionId());
        return s != null ? s.loginAt : si.getLastRequest().getTime();
    }

    private static String attrSeries(HttpServletRequest req) {
        Object v = req.getAttribute(AqjkRememberMeServices.SERIES_ATTR);
        return v instanceof String s && !s.isBlank() ? s : null;
    }
}

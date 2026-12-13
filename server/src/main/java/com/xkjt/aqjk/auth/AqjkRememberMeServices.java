package com.xkjt.aqjk.auth;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.authentication.rememberme.AbstractRememberMeServices;
import org.springframework.security.web.authentication.rememberme.InvalidCookieException;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationException;

import com.xkjt.aqjk.auth.AuditLog.Level;

/**
 * 记住我（令牌存本机 SQLite，只存哈希）。照 Spring 的 PersistentTokenBasedRememberMeServices 的做法（一台电脑一个 series，
 * 每用一次换一个 token），改了这些（第八轮"用户的决定"C、第十轮第 2 题 + 7.2.0 源码里看出来的坑）：
 * <ol>
 * <li><b>连续 7 天没用才失效</b>：按 last_used 算，每用一次 last_used 刷成现在（和 Spring 原版一样，别改成"登录满 7 天失效"，
 *     那样开着的大屏每 7 天被踢回登录页、报警声音跟着停）</li>
 * <li><b>先查账号再换令牌</b>：只有 VIEWER / OPERATOR、没停用、没到期、不用改密的才认；不认就删掉这条令牌、不发新 Cookie
 *     （Spring 原版先换令牌发 Cookie，最后才查账号状态，第十轮 2-3）</li>
 * <li><b>同一 series 排队、条件更新</b>：同一浏览器几个请求同时带着当前令牌到，只有第一个换令牌，后面的拿到的就是"刚换过的旧令牌"
 *     （第十轮 2-1：原来各换各的、互相盖掉，浏览器存下的那个库里没有，下次就被当成被盗）</li>
 * <li><b>换令牌留 15 秒宽限</b>：15 秒内旧令牌照样认，并把新令牌再发一遍（新令牌在内存里留 15 秒，库里只有哈希；
 *     服务重启后内存没了，就只认不发——浏览器从换令牌那个请求的响应拿新的）。Spring 原版会删掉这个账号的全部令牌并抛异常</li>
 * <li><b>退出、被挤下线、令牌对不上，只删本机这一条</b>：Spring 原版删这个账号的全部令牌——通用账号大家共用，
 *     一个人点退出就把所有领导电脑的免登录清光</li>
 * <li><b>任何一次表单登录都先删掉这台电脑原来那条</b>，没勾记住我就把 Cookie 也清掉（第十轮 2-2：公用电脑上前一个人勾了记住我、
 *     后一个人不勾登录，30 分钟没动后会被前一个人的令牌静默登成前一个人）</li>
 * </ol>
 */
public class AqjkRememberMeServices extends AbstractRememberMeServices {

    public static final String COOKIE = "aqjk-remember";
    public static final String PARAM = "remember-me";
    /** 请求属性：本次请求通过记住我登录/新签发的 series，供 SessionOccupancy 绑定名额。 */
    public static final String SERIES_ATTR = "aqjk.rememberSeries";

    private record Fresh(String token, long at) {}

    private final RememberMeTokens tokens;
    private final AuditLog audit;
    private final long graceMs;
    private final SessionOccupancy occupancy;
    private final SecureRandom random = new SecureRandom();
    /** 按 series 取锁（64 把轮流用）。 */
    private final Object[] locks = new Object[64];
    /** 刚换出去的新令牌（series → 令牌明文），只留宽限期那么久，给宽限期里的请求再发一遍用。 */
    private final ConcurrentHashMap<String, Fresh> fresh = new ConcurrentHashMap<>();

    public AqjkRememberMeServices(String key, AqjkUserDetailsService uds, RememberMeTokens tokens, AuditLog audit, AuthProperties p) {
        this(key, uds, tokens, audit, p, null);
    }

    public AqjkRememberMeServices(String key, AqjkUserDetailsService uds, RememberMeTokens tokens, AuditLog audit, AuthProperties p,
            SessionOccupancy occupancy) {
        super(key, uds);
        this.tokens = tokens;
        this.audit = audit;
        this.graceMs = p.rememberMeGraceSeconds() * 1000L;
        this.occupancy = occupancy;
        for (int i = 0; i < locks.length; i++) locks[i] = new Object();
        setCookieName(COOKIE);
        setParameter(PARAM);
        setTokenValiditySeconds(p.rememberMeDays() * 86_400);
        if (p.secureCookie()) setUseSecureCookie(true);
        setCookieCustomizer(c -> c.setAttribute("SameSite", "Lax"));
    }

    private long validityMs() {
        return getTokenValiditySeconds() * 1000L;
    }

    private String randomData() {
        byte[] b = new byte[16];
        random.nextBytes(b);
        return Base64.getEncoder().encodeToString(b);
    }

    private Object lockFor(String series) {
        return locks[Math.floorMod(series.hashCode(), locks.length)];
    }

    /** 请求里带的记住我 Cookie 是哪个 series（没有或格式不对返回 null）。 */
    private String seriesOf(HttpServletRequest request) {
        String value = extractRememberMeCookie(request);
        if (value == null || value.isEmpty()) return null;
        try {
            String[] parts = decodeCookie(value);
            return parts.length == 2 ? parts[0] : null;
        } catch (InvalidCookieException e) {
            return null;
        }
    }

    private void forget(String series) {
        tokens.delete(series);
        fresh.remove(series);
    }

    /**
     * 表单登录成功：先删掉这台电脑原来那条（不管是谁的），勾了记住我再发新的；没勾就把浏览器里的 Cookie 清掉。
     * 父类没勾时直接 return、什么都不清（7.2.0 {@code AbstractRememberMeServices.loginSuccess}）。
     */
    @Override
    public void loginSuccess(HttpServletRequest request, HttpServletResponse response, Authentication auth) {
        String old = seriesOf(request);
        if (old != null) forget(old);
        if (!rememberMeRequested(request, getParameter())) {
            cancelCookie(request, response);
            return;
        }
        onLoginSuccess(request, response, auth);
    }

    /** 勾了记住我：发一个新 series（这台电脑一条）。 */
    @Override
    protected void onLoginSuccess(HttpServletRequest request, HttpServletResponse response, Authentication auth) {
        if (!(auth.getPrincipal() instanceof AqjkUser u) || !u.role().canRememberMe()) {
            cancelCookie(request, response);
            return;
        }
        String series = randomData(), token = randomData();
        jakarta.servlet.http.HttpSession session = request.getSession(false);
        String sid = session == null ? null : session.getId();
        tokens.create(series, u.username(), token, request.getRemoteAddr(), System.currentTimeMillis(), sid);
        request.setAttribute(SERIES_ATTR, series);
        if (occupancy != null && sid != null) occupancy.bindSeries(sid, series);
        setCookie(new String[] { series, token }, getTokenValiditySeconds(), request, response);
    }

    @Override
    protected UserDetails processAutoLoginCookie(String[] cookie, HttpServletRequest request, HttpServletResponse response) {
        if (cookie.length != 2) throw new InvalidCookieException("记住我 Cookie 格式不对");
        String series = cookie[0], presented = cookie[1];
        synchronized (lockFor(series)) {
            RememberMeTokens.Token t = tokens.get(series);
            if (t == null) throw new RememberMeAuthenticationException("没有这个记住我令牌（可能已退出或过期）");
            long now = System.currentTimeMillis();

            if (t.lastUsed() + validityMs() < now) {
                forget(series);
                throw new RememberMeAuthenticationException("记住我已过期（连续 7 天没用）");
            }

            boolean current = RememberMeTokens.matches(presented, t.tokenHash());
            boolean grace = !current && RememberMeTokens.matches(presented, t.prevTokenHash())
                    && t.rotatedAt() != null && now - t.rotatedAt() <= graceMs;
            if (!current && !grace) {
                // 对不上：这条 series 的令牌被别人用过（Cookie 可能被拷走了）。只删这一条，记高危审计
                forget(series);
                audit.web("REMEMBER_ME_THEFT", Level.HIGH, t.username(), request.getRemoteAddr(), request.getRequestURI(),
                        "记住我令牌对不上（可能被盗用），已作废这台电脑的记住我");
                throw new RememberMeAuthenticationException("记住我令牌对不上");
            }

            UserDetails user = usableUser(series, t.username());

            if (current) {
                String next = randomData();
                if (!tokens.rotate(series, next, t.tokenHash(), now)) {
                    // 锁里只有别的进程（命令行）能动它：刚被删了或改了
                    fresh.remove(series);
                    throw new RememberMeAuthenticationException("记住我令牌刚被作废");
                }
                fresh.values().removeIf(f -> now - f.at() > graceMs);
                fresh.put(series, new Fresh(next, now));
                setCookie(new String[] { series, next }, getTokenValiditySeconds(), request, response);
            } else {
                // 刚换过：旧令牌照认；新令牌还在内存里就再发一遍（重启后没了就只认不发）
                Fresh f = fresh.get(series);
                if (f != null && RememberMeTokens.matches(f.token(), t.tokenHash()))
                    setCookie(new String[] { series, f.token() }, getTokenValiditySeconds(), request, response);
            }
            request.setAttribute(SERIES_ATTR, series);
            return user;
        }
    }

    /** 账号还能不能用记住我：不能就删掉这条令牌再拒绝（父类只清 Cookie、不删库）。 */
    private UserDetails usableUser(String series, String username) {
        UserDetails user;
        try {
            user = getUserDetailsService().loadUserByUsername(username);
        } catch (UsernameNotFoundException e) {
            forget(series);
            throw new RememberMeAuthenticationException("账号已删除");
        }
        if (!(user instanceof AqjkUser u) || !u.role().canRememberMe() || !u.isEnabled() || !u.isAccountNonExpired()
                || !u.isCredentialsNonExpired()) {
            forget(series);
            throw new RememberMeAuthenticationException("这个账号现在不能用记住我（停用、到期、该改密或角色不许）");
        }
        return user;
    }

    /** 退出（含被挤下线）：只删这台电脑的令牌。 */
    @Override
    public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        String series = seriesOf(request);
        if (series != null) forget(series);
        super.logout(request, response, authentication);
    }
}

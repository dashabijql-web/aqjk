package com.xkjt.aqjk.auth;

import java.io.IOException;
import java.util.Set;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.security.authentication.RememberMeAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationException;
import org.springframework.web.filter.OncePerRequestFilter;

import com.xkjt.aqjk.auth.AuditLog.Level;

/**
 * 放在记住我后面，登录状态定下来之后做三件事：
 * <ol>
 * <li><b>账号变了就踢</b>：会话里记的 token_version 和库里的不一样（改密、改范围、踢下线），或账号停用、到期，
 *     作废会话。怎么回看请求（{@link AuthJson#replyFor}）：页面导航跳回 {@code /?reason=changed}、接口和登录后才给的文件
 *     回 401 ACCOUNT_CHANGED、其余公开文件照常给。库里的状态在内存里缓存 statusCacheSeconds（10）秒，所以最多 10 秒生效</li>
 * <li><b>记"在用"</b>：{@code /api/**} 里除了 {@link #NOT_ACTIVITY}（轮询、健康检查）都算在用
 *     （含 POST /api/auth/touch：前端动鼠标键盘时报一次）；页面文件、语音包不算。
 *     刚由记住我重新登录的会话，从现在算起，并记一条审计</li>
 * <li><b>补 CSRF 令牌</b>：记住我重新登录时会清掉旧令牌，这里取一次，响应里就带上新的 XSRF-TOKEN</li>
 * </ol>
 * 不是 bean（在 {@link SecurityConfig} 里 new）：是 bean 的话 Spring Boot 会把它再挂到 Servlet 容器上（第十轮 1-2）。
 */
public class SessionGuardFilter extends OncePerRequestFilter {

    /** 10 秒一次的轮询：不算"在用"（等保要求没人操作 30 分钟要退出，大屏的轮询不能续命）。 */
    public static final Set<String> POLLING = Set.of("GET /api/screen", "GET /api/auth/state");
    /** 不算"在用"的接口：轮询 + 健康检查（监控探针带着 Cookie 调也不续命）。 */
    static final Set<String> NOT_ACTIVITY = union(POLLING, Set.of("GET /api/health"));

    private final AccountStatusCache statusCache;
    private final AuditLog audit;
    private final AuthJson json;
    private final SessionOccupancy occupancy;
    private final SecurityContextHolderStrategy holder = SecurityContextHolder.getContextHolderStrategy();

    public SessionGuardFilter(AccountStatusCache statusCache, AuditLog audit, AuthJson json, SessionOccupancy occupancy) {
        this.statusCache = statusCache;
        this.audit = audit;
        this.json = json;
        this.occupancy = occupancy;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = holder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AqjkUser u) {
            long now = System.currentTimeMillis();
            UserRepo.Status st = statusCache.get(u.id(), now);
            boolean changed = st == null || !st.enabled() || st.tokenVersion() != u.tokenVersion()
                    || (st.expiresAt() != null && now >= st.expiresAt());
            if (changed) {
                audit.web("ACCOUNT_CHANGED", Level.INFO, u.username(), req.getRemoteAddr(), req.getRequestURI(),
                        st == null ? "账号已删除" : !st.enabled() ? "账号已停用" : "密码、范围有变动或被踢下线，会话作废");
                invalidate(req.getSession(false));
                holder.clearContext();
                switch (AuthJson.replyFor(req)) {
                    case NAVIGATE -> json.backToLogin(req, res, "changed");
                    case JSON -> {
                        AuthJson.renderCsrf(req);
                        json.accountChanged(req, res);
                    }
                    case PASS -> chain.doFilter(req, res);
                }
                return;
            }
            HttpSession s = req.getSession(false);
            if (s != null) {
                try {
                    if (s.getAttribute(AuthJson.LAST_ACTIVE) == null) {
                        if (auth instanceof RememberMeAuthenticationToken) {
                            if (occupancy != null) {
                                try {
                                    occupancy.onRememberMeLogin(auth, req);
                                } catch (SessionAuthenticationException e) {
                                    invalidate(s);
                                    holder.clearContext();
                                    json.unauthorized(req, res, e);
                                    return;
                                }
                            }
                            audit.web("REMEMBER_ME_LOGIN", Level.INFO, u.username(), req.getRemoteAddr(), req.getRequestURI(), "记住我自动登录");
                        }
                        s.setAttribute(AuthJson.LAST_ACTIVE, now);
                    } else if (isActivity(req)) {
                        s.setAttribute(AuthJson.LAST_ACTIVE, now);
                    }
                    if (occupancy != null) occupancy.touch(s.getId(), now);
                } catch (IllegalStateException ignored) {
                    // 同一浏览器的另一个请求刚把会话作废了（超时、退出），这次不记
                }
            }
        }
        AuthJson.renderCsrf(req);
        chain.doFilter(req, res);
    }

    private static void invalidate(HttpSession s) {
        if (s == null) return;
        try {
            s.invalidate();
        } catch (IllegalStateException ignored) {
            // 已经作废了
        }
    }

    static boolean isActivity(HttpServletRequest req) {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        return path.startsWith("/api/") && !NOT_ACTIVITY.contains(req.getMethod() + " " + path);
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        java.util.Set<String> s = new java.util.HashSet<>(a);
        s.addAll(b);
        return Set.copyOf(s);
    }
}

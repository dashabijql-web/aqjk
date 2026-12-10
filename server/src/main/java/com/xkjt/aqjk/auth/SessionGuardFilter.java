package com.xkjt.aqjk.auth;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.security.authentication.RememberMeAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;

import com.xkjt.aqjk.auth.AuditLog.Level;

/**
 * 放在记住我后面，登录状态定下来之后做三件事：
 * <ol>
 * <li><b>账号变了就踢</b>：会话里记的 token_version 和库里的不一样（改密、改范围、踢下线），或账号停用、到期，
 *     作废会话、回 401 ACCOUNT_CHANGED。库里的状态在内存里缓存 statusCacheSeconds（10）秒，所以最多 10 秒生效</li>
 * <li><b>记"在用"</b>：{@code /api/**} 里除了轮询（{@link #POLLING}）都算在用（含 POST /api/auth/touch：前端动鼠标键盘时最多 5 分钟报一次）；
 *     页面文件、语音包不算。刚由记住我重新登录的会话，从现在算起，并记一条审计</li>
 * <li><b>补 CSRF 令牌</b>：记住我重新登录时会清掉旧令牌，这里取一次，响应里就带上新的 XSRF-TOKEN</li>
 * </ol>
 */
public class SessionGuardFilter extends OncePerRequestFilter {

    /** 10 秒一次的轮询：不算"在用"（等保要求没人操作 30 分钟要退出，大屏的轮询不能续命）。 */
    public static final Set<String> POLLING = Set.of("GET /api/screen", "GET /api/auth/state");

    private final UserRepo users;
    private final AuditLog audit;
    private final AuthJson json;
    private final long cacheMs;
    private final SecurityContextHolderStrategy holder = SecurityContextHolder.getContextHolderStrategy();

    private record Cached(UserRepo.Status status, long at) {}

    private final ConcurrentHashMap<Long, Cached> cache = new ConcurrentHashMap<>();

    public SessionGuardFilter(UserRepo users, AuditLog audit, AuthJson json, AuthProperties p) {
        this.users = users;
        this.audit = audit;
        this.json = json;
        this.cacheMs = p.statusCacheSeconds() * 1000L;
    }

    /** 命令行改了账号后不用等 10 秒（同一进程里调用时用；命令行是另一个进程，靠缓存到期）。 */
    public void evict(long userId) {
        cache.remove(userId);
    }

    private UserRepo.Status status(long id, long now) {
        Cached c = cache.get(id);
        if (c == null || now - c.at() > cacheMs) {
            c = new Cached(users.status(id), now);
            cache.put(id, c);
        }
        return c.status();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = holder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AqjkUser u) {
            long now = System.currentTimeMillis();
            UserRepo.Status st = status(u.id(), now);
            boolean changed = st == null || !st.enabled() || st.tokenVersion() != u.tokenVersion()
                    || (st.expiresAt() != null && now >= st.expiresAt());
            if (changed) {
                audit.web("ACCOUNT_CHANGED", Level.INFO, u.username(), req.getRemoteAddr(), req.getRequestURI(),
                        st == null ? "账号已删除" : !st.enabled() ? "账号已停用" : "密码、范围有变动或被踢下线，会话作废");
                HttpSession s = req.getSession(false);
                if (s != null) {
                    try {
                        s.invalidate();
                    } catch (IllegalStateException ignored) {
                        // 已经作废了
                    }
                }
                holder.clearContext();
                AuthJson.renderCsrf(req);
                json.accountChanged(req, res);
                return;
            }
            HttpSession s = req.getSession(false);
            if (s != null) {
                if (s.getAttribute(AuthJson.LAST_ACTIVE) == null) {
                    s.setAttribute(AuthJson.LAST_ACTIVE, now);
                    if (auth instanceof RememberMeAuthenticationToken)
                        audit.web("REMEMBER_ME_LOGIN", Level.INFO, u.username(), req.getRemoteAddr(), req.getRequestURI(), "记住我自动登录");
                } else if (isActivity(req)) {
                    s.setAttribute(AuthJson.LAST_ACTIVE, now);
                }
            }
        }
        AuthJson.renderCsrf(req);
        chain.doFilter(req, res);
    }

    static boolean isActivity(HttpServletRequest req) {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        return path.startsWith("/api/") && !POLLING.contains(req.getMethod() + " " + path);
    }
}

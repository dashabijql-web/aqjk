package com.xkjt.aqjk.auth;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;

import com.xkjt.aqjk.auth.AuditLog.Level;

/**
 * 30 分钟没动鼠标键盘就退出（第八轮"用户的决定"B）。放在记住我前面：
 * 会话里记的"上次在用"（{@link AuthJson#LAST_ACTIVE}）超过 idleTimeout，就作废会话；
 * 勾了记住我的，紧接着由后面的记住我静默重新登录（大屏整天开着不掉），没勾的这次请求回 401 SESSION_EXPIRED。
 * 哪些请求算"在用"见 {@link SessionGuardFilter}：GET /api/screen 这类 10 秒一次的轮询不算。
 */
public class IdleTimeoutFilter extends OncePerRequestFilter {

    private final AuditLog audit;
    private final long idleMs;
    private final SecurityContextHolderStrategy holder = SecurityContextHolder.getContextHolderStrategy();

    public IdleTimeoutFilter(AuditLog audit, AuthProperties p) {
        this.audit = audit;
        this.idleMs = p.idleTimeout().toMillis();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        HttpSession s = req.getSession(false);
        if (s != null) {
            Long last;
            try {
                last = (Long) s.getAttribute(AuthJson.LAST_ACTIVE);
            } catch (IllegalStateException e) {
                // 同一浏览器的另一个请求刚把会话作废了（多半是同时超时）：这次也当超时，不能抛 500（第十轮 3-2）
                holder.clearContext();
                req.setAttribute(AuthJson.IDLE_EXPIRED, Boolean.TRUE);
                chain.doFilter(req, res);
                return;
            }
            Authentication auth = holder.getContext().getAuthentication();
            long now = System.currentTimeMillis();
            if (last != null && auth != null && now - last > idleMs) {
                audit.web("SESSION_TIMEOUT", Level.INFO, auth.getName(), req.getRemoteAddr(), req.getRequestURI(),
                        (now - last) / 60_000 + " 分钟没操作");
                try {
                    s.invalidate();
                } catch (IllegalStateException ignored) {
                    // 已经作废了
                }
                holder.clearContext();
                req.setAttribute(AuthJson.IDLE_EXPIRED, Boolean.TRUE);
            }
        }
        chain.doFilter(req, res);
    }
}

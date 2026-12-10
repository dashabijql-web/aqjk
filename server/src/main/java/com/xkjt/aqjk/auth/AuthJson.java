package com.xkjt.aqjk.auth;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.RememberMeAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.session.SessionInformationExpiredEvent;

import com.xkjt.aqjk.auth.AuditLog.Level;

import tools.jackson.databind.json.JsonMapper;

/**
 * 登录相关的返回，一律 JSON、不跳转（页面是单页应用，第八轮第 4 题）：
 * <ul>
 * <li>没登录 401：{@code SESSION_EXPIRED}（超时）/ {@code KICKED_OUT}（别处登录挤掉）/ {@code ACCOUNT_CHANGED}（停用、改密、改范围）/ {@code UNAUTHORIZED}</li>
 * <li>没权限 403：{@code FORBIDDEN}（不说矿、测点存不存在）/ {@code CSRF}（令牌没带或过期，前端重取一次再发）</li>
 * <li>登录成功 200 + 账号信息；失败 401 + {@link LoginRejected} 的原因码</li>
 * </ul>
 * 例外：被挤下线、账号变了时，如果是浏览器打开页面（按 F5、敲地址），回 JSON 会让整个窗口显示一行字，
 * 所以改成跳回 {@code /?reason=kicked|changed}，登录框照原因提示（第十轮 3-1，见 {@link #replyFor}）。
 */
public class AuthJson {

    /** 会话里记"上次动鼠标键盘的时间"（毫秒）。 */
    public static final String LAST_ACTIVE = "aqjk.lastActive";
    /** 这次请求里会话因空闲超时被作废了（401 时回 SESSION_EXPIRED）。 */
    public static final String IDLE_EXPIRED = "aqjk.idleExpired";

    /** 被挤下线、账号变了时怎么回这次请求。 */
    public enum Reply {
        /** 浏览器打开页面：跳回登录页，带上原因 */
        NAVIGATE,
        /** 接口、登录后才给的文件、语音包：401 + JSON 原因码 */
        JSON,
        /** 其余公开文件（字体、地图等）：照常给 */
        PASS
    }

    /**
     * 判断请求是哪一种：{@code /api/}、{@code /assets/app/}、{@code /voice/} 下的是 JSON；
     * 其余 GET 且 Accept 里有 text/html 的（地址栏、F5、链接）是页面导航；剩下的放行。
     */
    public static Reply replyFor(HttpServletRequest req) {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        if (path.startsWith("/api/") || path.startsWith("/assets/app/") || path.startsWith("/voice/")) return Reply.JSON;
        String accept = req.getHeader("Accept");
        if ("GET".equals(req.getMethod()) && accept != null && accept.contains("text/html")) return Reply.NAVIGATE;
        return Reply.PASS;
    }

    private final JsonMapper json;
    private final AuditLog audit;
    private final AuthProperties props;
    private final CsrfTokenRepository csrfRepo;

    public AuthJson(JsonMapper json, AuditLog audit, AuthProperties props, CsrfTokenRepository csrfRepo) {
        this.json = json;
        this.audit = audit;
        this.props = props;
        this.csrfRepo = csrfRepo;
    }

    public void write(HttpServletResponse res, int status, Map<String, ?> body) throws IOException {
        if (res.isCommitted()) return;
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.setCharacterEncoding("UTF-8");
        res.setHeader("Cache-Control", "no-store");
        res.getWriter().write(json.writeValueAsString(body));
    }

    private static Map<String, Object> err(String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        return m;
    }

    /** 取一次 CSRF 令牌：Cookie 里没有（或刚被登录、退出清掉）时，这一下会把新的写进响应。 */
    public static void renderCsrf(HttpServletRequest req) {
        if (req.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken t) t.getToken();
    }

    /** 前端要的账号信息（不带密码、token_version）。 */
    public Map<String, Object> me(Authentication auth) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (auth == null || !(auth.getPrincipal() instanceof AqjkUser u)) {
            m.put("authenticated", false);
        } else {
            m.put("authenticated", true);
            Map<String, Object> user = new LinkedHashMap<>();
            user.put("username", u.username());
            user.put("displayName", u.displayName().isBlank() ? u.username() : u.displayName());
            user.put("role", u.role().name());
            user.put("roleLabel", u.role().label());
            user.put("scope", u.allMines() ? "ALL" : "MINES");
            user.put("mines", u.allMines() ? java.util.List.of() : u.mines().stream().sorted().toList());
            user.put("canExport", u.role().canExport());
            user.put("generic", u.generic());
            user.put("rememberMe", auth instanceof RememberMeAuthenticationToken);
            m.put("user", user);
        }
        m.put("idleTimeoutSeconds", props.idleTimeout().toSeconds());
        m.put("touchSeconds", props.touchSeconds());
        m.put("rememberMeDays", props.rememberMeDays());
        return m;
    }

    public void loginSuccess(HttpServletRequest req, HttpServletResponse res, Authentication auth) throws IOException {
        HttpSession s = req.getSession();
        s.setAttribute(LAST_ACTIVE, System.currentTimeMillis());
        boolean asked = isOn(req.getParameter(AqjkRememberMeServices.PARAM));
        boolean granted = asked && auth.getPrincipal() instanceof AqjkUser u && u.role().canRememberMe();
        audit.web("LOGIN_OK", Level.INFO, auth.getName(), req.getRemoteAddr(), req.getRequestURI(),
                granted ? "勾了记住我" : asked ? "勾了记住我，但这个角色不能用" : "");
        renderCsrf(req);
        write(res, 200, me(auth));
    }

    private static boolean isOn(String v) {
        return v != null && (v.equalsIgnoreCase("on") || v.equalsIgnoreCase("true") || v.equals("1") || v.equalsIgnoreCase("yes"));
    }

    public void loginFailure(HttpServletRequest req, HttpServletResponse res, AuthenticationException ex) throws IOException {
        Map<String, Object> m;
        if (ex instanceof LoginRejected r) {
            m = err(r.code(), r.getMessage());
            if (r.code().equals("BAD_CREDENTIALS")) m.put("left", r.left());
            if (r.code().equals("LOCKED")) m.put("retryAfter", r.retryAfter());
        } else {
            m = err("BAD_CREDENTIALS", "账号或密码不对");
        }
        renderCsrf(req);
        write(res, 401, m);
    }

    public void logoutSuccess(HttpServletRequest req, HttpServletResponse res, Authentication auth) throws IOException {
        if (auth != null) audit.web("LOGOUT", Level.INFO, auth.getName(), req.getRemoteAddr(), req.getRequestURI(), "");
        // 退出时 CsrfLogoutHandler 只删旧令牌、不像登录那样挂上新的，这里直接发一个新的（退出后接着就能登录）
        csrfRepo.saveToken(csrfRepo.generateToken(req), req, res);
        write(res, 200, Map.of("ok", true));
    }

    /** 没登录（或会话没了）。 */
    public void unauthorized(HttpServletRequest req, HttpServletResponse res, AuthenticationException ex) throws IOException {
        boolean expired = req.getAttribute(IDLE_EXPIRED) != null
                || (req.getRequestedSessionId() != null && !req.isRequestedSessionIdValid());
        write(res, 401, expired ? err("SESSION_EXPIRED", "登录已超时，请重新登录") : err("UNAUTHORIZED", "请先登录"));
    }

    public void denied(HttpServletRequest req, HttpServletResponse res, AccessDeniedException ex) throws IOException {
        if (ex instanceof CsrfException) {
            renderCsrf(req);
            write(res, 403, err("CSRF", "页面已过期，请刷新后再试"));
            return;
        }
        String user = req.getUserPrincipal() == null ? null : req.getUserPrincipal().getName();
        audit.web("ACCESS_DENIED", Level.WARN, user, req.getRemoteAddr(), req.getRequestURI(), req.getMethod() + " " + ex.getMessage());
        write(res, 403, err("FORBIDDEN", "无权访问"));
    }

    /**
     * 同一账号登录处数超了，这个会话被挤掉（ConcurrentSessionFilter 已经走过退出处理：会话作废、本机记住我删掉、
     * CSRF 令牌删掉）。补发新的 CSRF 令牌（不然登录页上第一次提交会 403），再按请求种类回。
     */
    public void kicked(SessionInformationExpiredEvent e) throws IOException, ServletException {
        HttpServletRequest req = e.getRequest();
        HttpServletResponse res = e.getResponse();
        Object p = e.getSessionInformation().getPrincipal();
        String user = p instanceof AqjkUser u ? u.username() : String.valueOf(p);
        audit.web("KICKED_OUT", Level.INFO, user, req.getRemoteAddr(), req.getRequestURI(), "同一账号在别处登录，超过同时登录处数，挤掉最早的");
        switch (replyFor(req)) {
            case NAVIGATE -> {
                csrfRepo.saveToken(csrfRepo.generateToken(req), req, res);
                backToLogin(req, res, "kicked");
            }
            case JSON -> {
                csrfRepo.saveToken(csrfRepo.generateToken(req), req, res);
                write(res, 401, err("KICKED_OUT", "账号已在其他位置登录，请重新登录"));
            }
            case PASS -> e.getFilterChain().doFilter(req, res);
        }
    }

    /** 页面导航时跳回登录页：{@code /?reason=kicked|changed}，前端读完就从地址栏去掉。 */
    public void backToLogin(HttpServletRequest req, HttpServletResponse res, String reason) throws IOException {
        if (res.isCommitted()) return;
        res.setHeader("Cache-Control", "no-store");
        res.sendRedirect(req.getContextPath() + "/?reason=" + reason);
    }

    public void accountChanged(HttpServletRequest req, HttpServletResponse res) throws IOException {
        write(res, 401, err("ACCOUNT_CHANGED", "账号已停用或权限有变动，请重新登录"));
    }
}

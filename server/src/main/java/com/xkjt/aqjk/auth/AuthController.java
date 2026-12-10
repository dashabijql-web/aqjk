package com.xkjt.aqjk.auth;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.xkjt.aqjk.auth.AuditLog.Level;
import com.xkjt.aqjk.auth.scope.PublicEndpoint;
import com.xkjt.aqjk.auth.scope.SessionEndpoint;
import com.xkjt.aqjk.local.LocalDb;

/**
 * 登录相关的接口（登录 POST /api/auth/login、退出 POST /api/auth/logout 由 Spring Security 的过滤器处理，不在这里）。
 * <ul>
 * <li>GET /api/auth/me：开页时问"登录没有、我是谁"，顺便种下 CSRF Cookie；没登录也回 200</li>
 * <li>GET /api/auth/state：轮询用（演示数据阶段代替 /api/screen），不算"在用"；会话没了回 401 + 原因码</li>
 * <li>POST /api/auth/touch：前端动了鼠标键盘时最多 5 分钟报一次"在用"</li>
 * <li>POST /api/auth/password：个人账号改密码（到期、被重置后登录不进去时用；要旧密码）</li>
 * </ul>
 */
@RestController
public class AuthController {

    private final AuthJson json;
    private final UserRepo users;
    private final LoginGuard guard;
    private final RememberMeTokens tokens;
    private final AuditLog audit;
    private final AuthProperties props;
    private final AccountStatusCache statusCache;
    private final LocalDb db;

    public AuthController(AuthJson json, UserRepo users, LoginGuard guard, RememberMeTokens tokens, AuditLog audit, AuthProperties props,
                          AccountStatusCache statusCache, LocalDb db) {
        this.json = json;
        this.users = users;
        this.guard = guard;
        this.tokens = tokens;
        this.audit = audit;
        this.props = props;
        this.statusCache = statusCache;
        this.db = db;
    }

    private static Authentication current() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        return a != null && a.getPrincipal() instanceof AqjkUser ? a : null;
    }

    @PublicEndpoint
    @GetMapping("/api/auth/me")
    public Map<String, Object> me(HttpServletRequest req) {
        AuthJson.renderCsrf(req);
        return json.me(current());
    }

    @SessionEndpoint
    @GetMapping("/api/auth/state")
    public Map<String, Object> state() {
        Authentication a = current();
        return Map.of("ok", true, "username", a == null ? "" : a.getName());
    }

    @SessionEndpoint
    @PostMapping("/api/auth/touch")
    public ResponseEntity<Void> touch() {
        return ResponseEntity.noContent().build(); // "在用"由 SessionGuardFilter 记
    }

    /**
     * 个人账号改密码：账号 + 旧密码 + 新密码。旧密码输错照样计数、照样锁（和登录同一套，同一账号同一台电脑排队做）。
     * 通用账号、管理员、审计员不能在网页上改（通用账号改了别人都登不进去；管理员、审计员用命令行）；停用、到期的也不能改。
     * 改完：token_version +1（别处登录的会话失效，本进程马上生效）、这个账号的记住我全作废（和改密一个事务），要重新登录。
     * 每次拒绝都记审计（第十轮 4-3）。
     */
    @PublicEndpoint
    @PostMapping("/api/auth/password")
    public ResponseEntity<Map<String, Object>> changePassword(@RequestParam String username, @RequestParam String oldPassword,
                                                              @RequestParam String newPassword, HttpServletRequest req) {
        String n = UserRepo.normalize(username);
        String name = n.length() > 64 ? n.substring(0, 64) : n;
        String ip = req.getRemoteAddr();
        return guard.serialized(name, ip, () -> doChangePassword(name, oldPassword, newPassword, ip, req));
    }

    private ResponseEntity<Map<String, Object>> doChangePassword(String name, String oldPassword, String newPassword, String ip,
                                                                 HttpServletRequest req) {
        long now = System.currentTimeMillis();
        String uri = req.getRequestURI();
        long wait = guard.lockedSeconds(name, ip, now);
        if (wait > 0) {
            audit.web("PASSWORD_CHANGE_FAIL", Level.WARN, name, ip, uri, "锁定中，还要等 " + wait + " 秒");
            return fail(401, "LOCKED", "连续输错次数太多，已锁定", Map.of("retryAfter", wait));
        }
        UserAccount a = name.isEmpty() ? null : users.find(name);
        if (!Passwords.matches(oldPassword, a == null ? null : a.passwordHash())) {
            int left = guard.onFailure(name, ip, now, a == null || a.allowSelfPwd());
            audit.web("PASSWORD_CHANGE_FAIL", Level.INFO, name, ip, uri, a == null ? "账号不存在" : "旧密码不对");
            long locked = guard.lockedSeconds(name, ip, now);
            return locked > 0 ? fail(401, "LOCKED", "连续输错次数太多，已锁定", Map.of("retryAfter", locked))
                    : fail(401, "BAD_CREDENTIALS", "账号或旧密码不对", Map.of("left", left));
        }
        guard.onSuccess(name, ip, now);
        String code = null, msg = null;
        if (!a.enabled()) { code = "DISABLED"; msg = "账号已停用，请联系系统管理员"; }
        else if (a.expired(now)) { code = "EXPIRED"; msg = "账号已到期，请联系系统管理员"; }
        else if (!a.role().webLogin()) { code = "CLI_ONLY"; msg = "管理员、审计员账号请在服务器本机用命令行改密码"; }
        else if (!a.allowSelfPwd()) { code = "NOT_ALLOWED"; msg = "通用账号不能自己改密码，请联系系统管理员"; }
        if (code != null) {
            audit.web("PASSWORD_CHANGE_DENIED", Level.WARN, name, ip, uri, code + " " + msg);
            return fail(403, code, msg, Map.of());
        }
        List<String> history = new java.util.ArrayList<>();
        history.add(a.passwordHash());
        history.addAll(UserRepo.history(a));
        List<String> bad = Passwords.check(newPassword, name, history.subList(0, Math.min(history.size(), props.passwordHistory())));
        if (!bad.isEmpty()) {
            audit.web("PASSWORD_CHANGE_FAIL", Level.INFO, name, ip, uri, "新密码不合要求：" + String.join("；", bad));
            return fail(400, "WEAK_PASSWORD", "新密码不合要求：" + String.join("；", bad), Map.of("problems", bad));
        }
        Integer removed = db.tx().execute(s -> {
            users.setPassword(a.id(), Passwords.hash(newPassword), false, props.passwordHistory(), now);
            return tokens.deleteUser(name);
        });
        statusCache.evict(a.id());
        int r = removed == null ? 0 : removed;
        audit.web("PASSWORD_CHANGED", Level.INFO, name, ip, uri, "本人改密码" + (r > 0 ? "，作废记住我 " + r + " 处" : ""));
        AuthJson.renderCsrf(req);
        return ResponseEntity.ok(Map.of("ok", true));
    }

    private static ResponseEntity<Map<String, Object>> fail(int status, String code, String message, Map<String, ?> extra) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        m.putAll(extra);
        return ResponseEntity.status(HttpStatus.valueOf(status)).body(m);
    }
}

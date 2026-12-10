package com.xkjt.aqjk.auth;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.WebAuthenticationDetails;

import com.xkjt.aqjk.auth.AuditLog.Level;

/**
 * 表单登录的账号密码检查。顺序有讲究：
 * <ol>
 * <li>先看锁没锁（锁着就不比密码）</li>
 * <li>比密码（账号不存在也拿假哈希算一遍，耗时一样）；不对就计数，提示"账号或密码不对，还可以再试 N 次"</li>
 * <li><b>密码对了</b>才告诉停用、到期、管理员只能用命令行、该改密码——不让没密码的人探出账号状态</li>
 * </ol>
 * 不用 Spring 自带的 DaoAuthenticationProvider：它在比密码之前就检查停用、锁定，等于把账号状态告诉了没密码的人。
 * 同一账号同一台电脑的请求排队做（{@link LoginGuard#serialized}），并发发一堆错密码也绕不过 5 次（第十轮 4-1）。
 */
public class LoginAuthenticator implements AuthenticationProvider {

    private final UserRepo users;
    private final LoginGuard guard;
    private final AuditLog audit;
    private final AuthProperties props;

    public LoginAuthenticator(UserRepo users, LoginGuard guard, AuditLog audit, AuthProperties props) {
        this.users = users;
        this.guard = guard;
        this.audit = audit;
        this.props = props;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        String name = UserRepo.normalize(authentication.getName());
        String username = name.length() > 64 ? name.substring(0, 64) : name;
        String password = authentication.getCredentials() == null ? "" : authentication.getCredentials().toString();
        String ip = authentication.getDetails() instanceof WebAuthenticationDetails d ? d.getRemoteAddress() : "?";
        return guard.serialized(username, ip, () -> check(username, password, ip, authentication));
    }

    private Authentication check(String username, String password, String ip, Authentication authentication) {
        long now = System.currentTimeMillis();
        long wait = guard.lockedSeconds(username, ip, now);
        if (wait > 0) {
            audit.web("LOGIN_FAIL", Level.WARN, username, ip, null, "锁定中，还要等 " + wait + " 秒");
            throw LoginRejected.locked(wait);
        }

        UserAccount a = username.isEmpty() ? null : users.find(username);
        if (!Passwords.matches(password, a == null ? null : a.passwordHash())) {
            // 通用账号（allow_self_pwd = 0）不算"整个账号"那一层（用户 12-10 定）
            int left = guard.onFailure(username, ip, now, a == null || a.allowSelfPwd());
            audit.web("LOGIN_FAIL", Level.INFO, username, ip, null, a == null ? "账号不存在" : "密码不对");
            long locked = guard.lockedSeconds(username, ip, now);
            throw locked > 0 ? LoginRejected.locked(locked) : LoginRejected.bad(left);
        }

        // 密码对了，再看账号状态
        String reject = null, code = null;
        if (!a.enabled()) { code = "DISABLED"; reject = "账号已停用，请联系系统管理员"; }
        else if (a.expired(now)) { code = "EXPIRED"; reject = "账号已到期，请联系系统管理员"; }
        else if (!a.role().webLogin()) { code = "CLI_ONLY"; reject = "管理员、审计员账号暂时只能在服务器本机用命令行操作"; }
        else if (a.passwordExpired(now, props.passwordMaxAgeDays())) {
            code = "PWD_EXPIRED";
            reject = a.mustChangePwd() ? "初始密码要先改成自己的" : "密码已用满 " + props.passwordMaxAgeDays() + " 天，请先改密码";
        }
        if (reject != null) {
            guard.onSuccess(username, ip, now); // 密码是对的，不算输错
            audit.web("LOGIN_DENIED", code.equals("PWD_EXPIRED") ? Level.INFO : Level.WARN, username, ip, null, code + " " + reject);
            throw new LoginRejected(code, reject, 0, 0);
        }

        guard.onSuccess(username, ip, now);
        users.recordLogin(a.id(), ip, now);
        AqjkUser user = AqjkUser.of(a, now, props.passwordMaxAgeDays());
        UsernamePasswordAuthenticationToken ok = UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities());
        ok.setDetails(authentication.getDetails());
        return ok;
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
    }
}

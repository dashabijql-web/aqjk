package com.xkjt.aqjk.auth;

import java.security.SecureRandom;
import java.util.Base64;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.rememberme.AbstractRememberMeServices;
import org.springframework.security.web.authentication.rememberme.InvalidCookieException;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationException;

import com.xkjt.aqjk.auth.AuditLog.Level;

/**
 * 记住我（令牌存本机 SQLite）。照 Spring 的 PersistentTokenBasedRememberMeServices 的做法（一台电脑一个 series，
 * 每用一次换一个 token），改了 4 处（第八轮"用户的决定"C + 7.2.0 源码里看出来的坑）：
 * <ol>
 * <li><b>连续 7 天没用才失效</b>：按 last_used 算，每用一次 last_used 刷成现在（和 Spring 原版一样，别改成"登录满 7 天失效"，
 *     那样开着的大屏每 7 天被踢回登录页、报警声音跟着停）</li>
 * <li><b>只有 VIEWER / OPERATOR 能用</b>：管理员、审计员勾了也不发令牌；续登录时角色变了也不认</li>
 * <li><b>换令牌留 15 秒宽限</b>：同一浏览器几个请求同时带着旧令牌到，15 秒内旧令牌照样认（并把新令牌再发给它），
 *     不当成被盗——Spring 原版会删掉这个账号的全部令牌并抛异常（还会变成 500）</li>
 * <li><b>退出、被挤下线、令牌对不上，只删本机这一条</b>：Spring 原版删这个账号的全部令牌——通用账号大家共用，
 *     一个人点退出就把所有领导电脑的免登录清光</li>
 * </ol>
 */
public class AqjkRememberMeServices extends AbstractRememberMeServices {

    public static final String COOKIE = "aqjk-remember";
    public static final String PARAM = "remember-me";

    private final RememberMeTokens tokens;
    private final AuditLog audit;
    private final long graceMs;
    private final SecureRandom random = new SecureRandom();

    public AqjkRememberMeServices(String key, AqjkUserDetailsService uds, RememberMeTokens tokens, AuditLog audit, AuthProperties p) {
        super(key, uds);
        this.tokens = tokens;
        this.audit = audit;
        this.graceMs = p.rememberMeGraceSeconds() * 1000L;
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

    /** 登录成功且勾了记住我：发一个新 series（这台电脑一条）。 */
    @Override
    protected void onLoginSuccess(HttpServletRequest request, HttpServletResponse response, Authentication auth) {
        if (!(auth.getPrincipal() instanceof AqjkUser u) || !u.role().canRememberMe()) {
            cancelCookie(request, response);
            return;
        }
        String series = randomData(), token = randomData();
        tokens.create(series, u.username(), token, request.getRemoteAddr(), System.currentTimeMillis());
        setCookie(new String[] { series, token }, getTokenValiditySeconds(), request, response);
    }

    @Override
    protected UserDetails processAutoLoginCookie(String[] cookie, HttpServletRequest request, HttpServletResponse response) {
        if (cookie.length != 2) throw new InvalidCookieException("记住我 Cookie 格式不对");
        String series = cookie[0], presented = cookie[1];
        RememberMeTokens.Token t = tokens.get(series);
        if (t == null) throw new RememberMeAuthenticationException("没有这个记住我令牌（可能已退出或过期）");
        long now = System.currentTimeMillis();
        String ip = request.getRemoteAddr();

        if (t.lastUsed() + validityMs() < now) {
            tokens.delete(series);
            throw new RememberMeAuthenticationException("记住我已过期（连续 7 天没用）");
        }

        String current;
        if (presented.equals(t.token())) {
            current = randomData();
            tokens.rotate(series, current, t.token(), now);
        } else if (presented.equals(t.prevToken()) && t.rotatedAt() != null && now - t.rotatedAt() <= graceMs) {
            current = t.token(); // 刚换过：旧令牌照认，把新的再发一遍
        } else {
            // 对不上：这条 series 的令牌被别人用过（Cookie 可能被拷走了）。只删这一条，记高危审计
            tokens.delete(series);
            audit.web("REMEMBER_ME_THEFT", Level.HIGH, t.username(), ip, request.getRequestURI(),
                    "记住我令牌对不上（可能被盗用），已作废这台电脑的记住我");
            throw new RememberMeAuthenticationException("记住我令牌对不上");
        }

        UserDetails user = getUserDetailsService().loadUserByUsername(t.username());
        if (!(user instanceof AqjkUser u) || !u.role().canRememberMe()) {
            tokens.delete(series);
            throw new RememberMeAuthenticationException("这个账号不能用记住我");
        }
        setCookie(new String[] { series, current }, getTokenValiditySeconds(), request, response);
        return user; // 停用、到期、该改密在父类的 userDetailsChecker 里挡（挡了会清掉 Cookie）
    }

    /** 退出（含被挤下线）：只删这台电脑的令牌。 */
    @Override
    public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        String value = extractRememberMeCookie(request);
        if (value != null && !value.isEmpty()) {
            try {
                String[] parts = decodeCookie(value);
                if (parts.length == 2) tokens.delete(parts[0]);
            } catch (InvalidCookieException ignored) {
                // 格式不对就只清 Cookie
            }
        }
        super.logout(request, response, authentication);
    }
}

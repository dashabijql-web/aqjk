package com.xkjt.aqjk.auth;

import java.io.Serializable;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

/**
 * 登录后放在会话里的"这个人是谁、能看什么"（不可变，不带密码）。
 * 权限范围只从这里取，不信前端传的矿（第八轮第 3 题）。账号停用、改密、改范围时 token_version 会变，
 * {@link SessionGuardFilter} 发现和这里记的不一样就把会话作废。
 *
 * @param allMines true = 全部矿（以后新加的矿也算）；false = 只看 {@code mines}（12 位矿编码）
 * @param generic  通用账号（不能自己改密码、不强制定期改密）
 */
public record AqjkUser(
        long id,
        String username,
        String displayName,
        Role role,
        boolean allMines,
        Set<String> mines,
        long tokenVersion,
        int maxSessions,
        boolean generic,
        boolean enabled,
        boolean accountNonExpired,
        boolean credentialsNonExpired) implements UserDetails, Serializable {

    public static AqjkUser of(UserAccount a, long now, int pwdMaxAgeDays) {
        return new AqjkUser(a.id(), a.username(), a.displayName(), a.role(), a.allMines(), Set.copyOf(a.mines()),
                a.tokenVersion(), a.maxSessions(), !a.allowSelfPwd(), a.enabled(), !a.expired(now),
                !a.passwordExpired(now, pwdMaxAgeDays));
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority(role.authority()));
    }

    @Override
    public String getPassword() {
        return ""; // 密码只在登录那一下比对，不带进会话
    }

    @Override
    public String getUsername() { return username; }

    @Override
    public boolean isEnabled() { return enabled; }

    @Override
    public boolean isAccountNonExpired() { return accountNonExpired; }

    @Override
    public boolean isCredentialsNonExpired() { return credentialsNonExpired; }

    // 会话登记表（同时登录几处）按 equals / hashCode 认人：同一个账号就是同一个人
    @Override
    public boolean equals(Object o) {
        return o instanceof AqjkUser u && u.username.equals(username);
    }

    @Override
    public int hashCode() {
        return username.hashCode();
    }
}

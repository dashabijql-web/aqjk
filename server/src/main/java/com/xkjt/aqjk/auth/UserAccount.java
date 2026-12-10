package com.xkjt.aqjk.auth;

import java.util.Set;

/**
 * sys_user 一行（加上能看的矿）。时间都是毫秒数。
 *
 * @param allMines     true = scope_type ALL（全部矿，以后新加的矿也算）；false = 只看 {@code mines}
 * @param allowSelfPwd false = 通用账号：不能自己改密码、不强制定期改密
 */
public record UserAccount(
        long id,
        String username,
        String displayName,
        String department,
        String passwordHash,
        String prevPwdHashes,
        Role role,
        boolean allMines,
        Set<String> mines,
        int maxSessions,
        boolean allowSelfPwd,
        boolean enabled,
        boolean mustChangePwd,
        long pwdChangedAt,
        long tokenVersion,
        Long expiresAt,
        Long lastLoginAt,
        String lastLoginIp,
        String remark,
        long createdAt) {

    /** 账号到期了（用户定通用账号不设到期，这里只给以后的临时账号用）。 */
    public boolean expired(long now) {
        return expiresAt != null && now >= expiresAt;
    }

    /** 个人账号要改密码了：管理员重置过（must_change_pwd），或超过 maxAgeDays 天没改。通用账号不强制。 */
    public boolean passwordExpired(long now, int maxAgeDays) {
        if (!allowSelfPwd) return false;
        return mustChangePwd || now - pwdChangedAt > maxAgeDays * 86_400_000L;
    }

    @Override
    public String toString() { // 别让密码哈希进日志
        return "UserAccount[id=" + id + ", username=" + username + ", role=" + role + ", allMines=" + allMines
                + ", mines=" + mines + ", enabled=" + enabled + ", tokenVersion=" + tokenVersion + "]";
    }
}

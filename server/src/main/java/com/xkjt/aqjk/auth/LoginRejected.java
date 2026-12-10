package com.xkjt.aqjk.auth;

import org.springframework.security.core.AuthenticationException;

/**
 * 登录没成功，带上原因码（前端按码显示，第八轮第 7 题）：
 * <ul>
 * <li>BAD_CREDENTIALS 账号或密码不对（账号不存在也是这个），{@code left} = 这台电脑还能再试几次</li>
 * <li>LOCKED 锁着，{@code retryAfter} = 还要等几秒</li>
 * <li>DISABLED 账号停用；EXPIRED 账号到期；CLI_ONLY 管理员、审计员账号（第二阶段只能在服务器本机用命令行）；
 *     PWD_EXPIRED 个人账号该改密码了（用 POST /api/auth/password 改完再登录）——这几个都是密码对了才会告诉</li>
 * </ul>
 */
public class LoginRejected extends AuthenticationException {

    private final String code;
    private final int left;
    private final long retryAfter;

    public LoginRejected(String code, String message, int left, long retryAfter) {
        super(message);
        this.code = code;
        this.left = left;
        this.retryAfter = retryAfter;
    }

    public static LoginRejected bad(int left) {
        return new LoginRejected("BAD_CREDENTIALS", "账号或密码不对", left, 0);
    }

    public static LoginRejected locked(long seconds) {
        return new LoginRejected("LOCKED", "连续输错次数太多，已锁定", 0, seconds);
    }

    public String code() { return code; }

    public int left() { return left; }

    public long retryAfter() { return retryAfter; }
}

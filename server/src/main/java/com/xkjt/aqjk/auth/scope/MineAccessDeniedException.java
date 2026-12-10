package com.xkjt.aqjk.auth.scope;

/** 要看的矿不在账号的范围里（或账号根本不能看业务数据）。回 403，不说矿存不存在，记审计。 */
public class MineAccessDeniedException extends RuntimeException {

    private final String detail;

    public MineAccessDeniedException(String detail) {
        super("无权访问该矿井数据");
        this.detail = detail;
    }

    /** 记审计用：要了什么、账号能看什么。 */
    public String detail() { return detail; }
}

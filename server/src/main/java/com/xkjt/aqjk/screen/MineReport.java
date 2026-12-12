package com.xkjt.aqjk.screen;

import com.xkjt.aqjk.oracle.DbTime;

/** 同一条矿方填报中的原因与处置，不把不同版本的两段话拼到一起。无需人员姓名。 */
public record MineReport(String reason, String handle, String enteredAt) {
    static MineReport of(String reason, String handle, String enteredAt) {
        reason = OracleSource.trim(reason);
        handle = OracleSource.trim(handle);
        if (reason == null && handle == null) return null;
        var time = DbTime.parse(enteredAt);
        return new MineReport(reason, handle, time == null ? null : DbTime.fmt(time));
    }
}

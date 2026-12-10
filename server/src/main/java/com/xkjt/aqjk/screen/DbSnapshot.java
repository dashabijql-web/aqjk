package com.xkjt.aqjk.screen;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

import com.xkjt.aqjk.oracle.DbException;

/**
 * 一个库此刻的快照（不可变，每轮采集完整体换掉）。查库失败时不清空，保留上一次成功的数，只是各类数据的"最后成功时间"不再往前走——
 * A5 拿这些判断"数据滞后 X 分钟""连接中断"，<b>不能把没取到当成 0</b>。
 *
 * @param version   第几份快照（每换一次加 1；A4 投影结果的缓存键要带上它）
 * @param now       这份快照的数据时刻：最后一次实时成功时库的时钟（sysdate）。库连不上时停在那一刻（第十一轮 #21：
 *                  不把"连不上"改写成"矿离线、0 在线"）；实时一次都没成功过时是本机时钟
 * @param realtime  实时表、各矿最后上传
 * @param alarms    报警（全量 + 每 10 秒增量）
 * @param reconcile 报警全量（启动、每 30 分钟对账）单独记一份：增量成功不会盖掉对账失败
 * @param stats     5 分钟统计（曲线）
 * @param mines     这个库里展示的矿（矿编码 → 情况），顺序同 application.yml
 */
public record DbSnapshot(String db, String name, long version, Instant builtAt, LocalDateTime now, Part realtime, Part alarms,
        Part reconcile, Part stats, Map<String, MineFacts> mines) {

    /**
     * 一类数据的状态。
     *
     * @param loaded     至少成功载入过一次（false 时快照里这类数据是空的，<b>不是 0</b>）
     * @param okAt       最后一次成功
     * @param failAt     最后一次失败
     * @param error      最后一次失败的原因（技术说明，写日志、给运维看；成功后清空）
     * @param errorKind  最后一次失败的种类（A5 按它给人看的提示；成功后清空）
     * @param failsInRow 连续失败了几次（成功后清零；偶尔一次和一直连不上分得开）
     */
    public record Part(boolean loaded, Instant okAt, Instant failAt, String error, DbException.Kind errorKind, int failsInRow) {
        public static final Part NEVER = new Part(false, null, null, null, null, 0);

        Part ok(Instant t) {
            return new Part(true, t, failAt, null, null, 0);
        }

        Part fail(Instant t, DbException e) {
            return new Part(loaded, okAt, t, e.getMessage(), e.kind(), failsInRow + 1);
        }
    }
}

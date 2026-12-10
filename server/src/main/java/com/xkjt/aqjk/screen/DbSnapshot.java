package com.xkjt.aqjk.screen;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 一个库此刻的快照（不可变，每轮采集完整体换掉）。查库失败时不清空，保留上一轮的数，只是各类数据的"最后成功时间"不再往前走——
 * A5 拿这些时间判断"数据滞后 X 分钟""连接中断"，<b>不能把没取到当成 0</b>。
 *
 * @param version     第几份快照（每换一次加 1；A4 投影结果的缓存键要带上它）
 * @param now         算这份快照时库的时钟（本机时钟 + 最近一次实时一轮量到的和 sysdate 的差；一次都没量到时用本机时钟）
 * @param realtime    实时表、各矿最后上传：最后成功时间、最近一次错误
 * @param alarms      报警（全量 + 增量）
 * @param stats       5 分钟统计（曲线）
 * @param mines       这个库里展示的矿（矿编码 → 情况），顺序同 application.yml
 */
public record DbSnapshot(String db, String name, long version, Instant builtAt, LocalDateTime now, Part realtime, Part alarms,
        Part stats, Map<String, MineFacts> mines) {

    /**
     * 一类数据的状态。
     *
     * @param loaded    至少成功载入过一次（false 时快照里这类数据是空的，<b>不是 0</b>）
     * @param okAt      最后一次成功
     * @param failAt    最后一次失败
     * @param error     最后一次失败的原因（成功后清空）
     */
    public record Part(boolean loaded, Instant okAt, Instant failAt, String error) {
        public static final Part NEVER = new Part(false, null, null, null);

        Part ok(Instant t) {
            return new Part(true, t, failAt, null);
        }

        Part fail(Instant t, String why) {
            return new Part(loaded, okAt, t, why);
        }
    }
}

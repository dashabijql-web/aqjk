package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import com.xkjt.aqjk.oracle.DbException;

import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Monitor;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Reading;
import com.xkjt.aqjk.screen.Rows.Stat;

/**
 * 一个库的取数（正式是 {@link OracleSource}，测试用假的）。出错一律抛 {@link com.xkjt.aqjk.oracle.DbException}。
 * 时间都按库的时钟（sysdate），不按本机时钟：解析程序写的 UPDATETIME 也是库那边的时间。
 */
interface Source {

    /**
     * 实时一轮：库的时钟、各矿最后上传、实时表，和报警增量。<b>放在同一个只读事务里</b>：Oracle 的只读事务里几条查询看到的是同一时刻的库，
     * 实时表的报警状态和报警表对得上。
     *
     * @param now          sysdate（先取它，增量的下一次起点按它算）
     * @param lastUpload   矿编码 → MINE_INFO.LAST_TIME_SERVER
     * @param sensors      这个库里展示的矿的有效测点
     * @param alarmChanges UPDATETIME ≥ alarmSince 的报警行；没要增量（alarmSince 是 null）、或报警增量出错时是 null
     * @param alarmError   报警增量出错（今年的报警表看不到、超时等）；<b>只算报警这一类出错，实时表照样能用</b>（第十一轮 #1）
     */
    record Realtime(LocalDateTime now, Map<String, LocalDateTime> lastUpload, List<Sensor> sensors, List<Alarm> alarmChanges,
            DbException alarmError, List<Rows.Station> stations) {
        Realtime(LocalDateTime now, Map<String, LocalDateTime> lastUpload, List<Sensor> sensors, List<Alarm> alarmChanges,
                DbException alarmError) {
            this(now, lastUpload, sensors, alarmChanges, alarmError, null);
        }
    }

    /** 报警全量：now 是查之前的 sysdate（之后改的由下一次增量补上），rows 是 windowStart 以来开始的和所有没结束的。 */
    record AlarmLoad(LocalDateTime now, List<Alarm> rows) {}

    /** @param alarmSince 报警增量从哪个 UPDATETIME 开始；null = 这次不取增量 */
    Realtime realtime(LocalDateTime alarmSince);

    /** @param windowStart 内存里留多少天的报警（没结束的不管多久都要） */
    AlarmLoad alarmsFull(LocalDateTime windowStart);

    /**
     * 5 分钟统计里开始时间在 [from, to) 的行（这个库里展示的矿）。
     *
     * @param gasOnly true = 只要甲烷、CO 测点（启动时补 24 小时曲线，量小）；false = 全部模拟量（每 5 分钟的增量，统计判报警要用）
     */
    List<Stat> stats(LocalDateTime from, LocalDateTime to, boolean gasOnly);

    /**
     * 一个测点 [from, to) 之间矿上传的每一条实时读数（日表 SENSOR_MONITOR_年月日，按 UPDATETIME 排好；跨天的拆开查）。
     * 统计判报警看"那 5 分钟里有没有标校、故障"、内存里没有的状态位历史，定点查它（按测点索引，一次几十行）。
     */
    List<Reading> readings(String sensorCode, LocalDateTime from, LocalDateTime to);

    /**
     * [from, to) 之间这个库展示的矿传的全部实时读数（日表，按 UPDATETIME 索引取，不排序）。停机补算用，一次取 5 分钟一段
     * （12-12 量的：一段新疆 1 万行左右、陕甘 1 万、托管 2 万；三个库看过执行计划，都是 UPDATETIME 索引范围扫）。
     */
    List<Monitor> monitor(LocalDateTime from, LocalDateTime to);

    /** 单矿恢复补算。生产数据源在 SQL 里限制矿，测试数据源也只返回该矿。 */
    default List<Monitor> monitor(String mine, LocalDateTime from, LocalDateTime to) {
        return monitor(from,to).stream().filter(r -> r.sensor().startsWith(mine)).toList();
    }

    default List<Stat> stats(String mine, LocalDateTime from, LocalDateTime to) {
        return stats(from,to,false).stream().filter(r -> mine.equals(r.mine())).toList();
    }
}

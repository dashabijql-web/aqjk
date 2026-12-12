package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.alarm;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.sensor;
import static com.xkjt.aqjk.screen.Fx.stat;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;

/**
 * 采集器的流程：先全量后增量、增量起点、某一类出错只记那一类、库断了快照冻住、补统计分段和断点续补、全量失败不每 10 秒重扫、
 * 矿时钟慢也不误判离线。方法名里的 #N 是第十一轮存档"逐条对照"的序号。
 */
class DbCollectorTest {

    /** 可以拨的钟（本机时钟；库的时钟由假数据源给）。 */
    static final class TestClock extends Clock {
        Instant now;

        TestClock(LocalDateTime t) {
            now = t.atZone(DbTime.ZONE).toInstant();
        }

        void plus(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return DbTime.ZONE;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** 假数据源：记下每次调用的参数，结果按字段给，置了 fail 就抛错。 */
    static final class FakeSource implements Source {
        final TestClock clock;
        final List<String> calls = new ArrayList<>();
        List<Sensor> sensors = new ArrayList<>();
        Map<String, LocalDateTime> last = new HashMap<>();
        List<Alarm> full = new ArrayList<>();
        List<Alarm> changes = new ArrayList<>();
        List<Stat> stats = new ArrayList<>();
        List<Rows.Reading> readings = new ArrayList<>();
        /** 日表（停机补算按时间段取） */
        List<Rows.Monitor> monitor = new ArrayList<>();
        /** 日表从这一刻起的段取不到（模拟补算中途出错） */
        LocalDateTime failMonitorFrom;
        DbException alarmError;
        boolean failRealtime, failFull;
        LocalDateTime failStatsFrom;
        /** 查一次日表花多久（拨钟） */
        Duration readingCost = Duration.ZERO;
        /** 库的时钟比本机快多少 */
        Duration skew = Duration.ofSeconds(30);

        FakeSource(TestClock clock) {
            this.clock = clock;
        }

        LocalDateTime dbNow() {
            return LocalDateTime.ofInstant(clock.now, DbTime.ZONE).plus(skew).withNano(0);
        }

        @Override
        public Realtime realtime(LocalDateTime alarmSince) {
            calls.add("realtime since=" + (alarmSince == null ? "-" : DbTime.fmt(alarmSince)));
            if (failRealtime) throw new DbException("sg", DbException.Kind.UNAVAILABLE, "连不上");
            return new Realtime(dbNow(), new HashMap<>(last), List.copyOf(sensors),
                    alarmSince == null || alarmError != null ? null : List.copyOf(changes), alarmSince == null ? null : alarmError);
        }

        @Override
        public AlarmLoad alarmsFull(LocalDateTime windowStart) {
            calls.add("full from=" + DbTime.fmt(windowStart));
            if (failFull) throw new DbException("sg", DbException.Kind.TIMEOUT, "超时");
            return new AlarmLoad(dbNow(), List.copyOf(full));
        }

        @Override
        public List<Rows.Reading> readings(String sensorCode, LocalDateTime from, LocalDateTime to) {
            calls.add("readings " + sensorCode + " " + DbTime.fmt(from) + " ~ " + DbTime.fmt(to));
            clock.plus(readingCost);
            return List.copyOf(readings);
        }

        @Override
        public List<Rows.Monitor> monitor(LocalDateTime from, LocalDateTime to) {
            calls.add("monitor " + DbTime.fmt(from) + " ~ " + DbTime.fmt(to));
            if (failMonitorFrom != null && !to.isBefore(failMonitorFrom.plusSeconds(1)) && from.isBefore(failMonitorFrom.plusSeconds(1)))
                throw new DbException("sg", DbException.Kind.TIMEOUT, "超时");
            List<Rows.Monitor> out = new ArrayList<>();
            for (Rows.Monitor m : monitor) if (!m.time().isBefore(from) && m.time().isBefore(to)) out.add(m);
            return out;
        }

        @Override
        public List<Stat> stats(LocalDateTime from, LocalDateTime to, boolean gasOnly) {
            calls.add("stats " + DbTime.fmt(from) + " ~ " + DbTime.fmt(to) + (gasOnly ? " 气体" : ""));
            if (failStatsFrom != null && !from.isBefore(failStatsFrom)) throw new DbException("sg", DbException.Kind.TIMEOUT, "超时");
            List<Stat> out = new ArrayList<>();
            for (Stat s : stats) if (!s.start().isBefore(from) && s.start().isBefore(to)) out.add(s);
            return out;
        }
    }

    private final TestClock clock = new TestClock(t("2026-12-10 21:40:00"));
    private final FakeSource src = new FakeSource(clock);
    private final AtomicReference<DbSnapshot> snap = new AtomicReference<>();
    private final DbCollector c = new DbCollector("sg", "陕甘库", Fx.SG_MINES, src, Fx.rules(), CollectProperties.defaults(), clock,
            Runnable::run, snap::set);

    private static final String SMOKE = code(GJH, "1008", "0320408D");

    private void normalData() {
        src.sensors.add(sensor(GJH, "1008", "0320408D", "烟雾", null, null, 0, t("2026-12-10 21:39:50"), null));
        src.last.put(GJH, t("2026-12-10 21:39:40"));
        src.last.put(XINAN, t("2026-12-10 21:39:40"));
    }

    /** 拨钟 10 秒、各矿最后上传跟着往前走（矿在正常上传）、跑一轮实时。 */
    private void tick() {
        clock.plus(Duration.ofSeconds(10));
        src.last.replaceAll((k, v) -> v.plusSeconds(10));
        c.realtimeCycle();
    }

    @Test
    void 第一轮先全量再实时_增量从全量那一刻往回30分钟() {
        normalData();
        src.full.add(alarm("1", SMOKE, "004", "2026-12-10 20:51:04", "2026-12-10 20:52:52", "x"));
        c.realtimeCycle();
        assertThat(src.calls).containsExactly("full from=2026-11-05 00:00:00", "realtime since=2026-12-10 21:10:30");
        DbSnapshot s = snap.get();
        assertThat(s.realtime().loaded()).isTrue();
        assertThat(s.alarms().loaded()).isTrue();
        assertThat(s.reconcile().loaded()).isTrue();
        assertThat(s.now()).isEqualTo(t("2026-12-10 21:40:30")); // 库的时钟
        assertThat(s.mines().get(GJH).events()).hasSize(1);
        assertThat(s.mines().get(GJH).offline()).isFalse();

        // 第二轮：报警开始了；增量起点 = 上一轮库的时钟 − 30 分钟
        src.sensors.set(0, sensor(GJH, "1008", "0320408D", "烟雾", null, "004", 128, t("2026-12-10 21:40:35"), null));
        src.changes.add(alarm("2", SMOKE, "004", "2026-12-10 21:40:20", null, "2026-12-10 21:40:21"));
        tick();
        assertThat(src.calls.get(2)).isEqualTo("realtime since=2026-12-10 21:10:30");
        assertThat(snap.get().mines().get(GJH).ongoing()).hasSize(1);
        tick();
        assertThat(src.calls.get(3)).isEqualTo("realtime since=2026-12-10 21:10:40");
    }

    @Test
    void 库断了_21_23_快照冻在最后一次成功_过了10分钟也不变成离线_连续失败次数和种类() {
        normalData();
        src.full.add(alarm("1", SMOKE, "004", "2026-12-10 21:35:00", null, "x"));
        src.sensors.set(0, sensor(GJH, "1008", "0320408D", "烟雾", null, "004", 128, t("2026-12-10 21:39:50"), null));
        c.realtimeCycle();
        assertThat(snap.get().mines().get(GJH).ongoing()).hasSize(1);
        long v = snap.get().version();
        src.failRealtime = true;
        for (int i = 0; i < 70; i++) tick(); // 11 分 40 秒连不上
        DbSnapshot s = snap.get();
        assertThat(s.version()).isGreaterThan(v);
        assertThat(s.now()).isEqualTo(t("2026-12-10 21:40:30")); // 停在最后一次成功
        assertThat(s.realtime().loaded()).isTrue();
        assertThat(s.realtime().error()).isEqualTo("连不上");
        assertThat(s.realtime().errorKind()).isEqualTo(DbException.Kind.UNAVAILABLE);
        assertThat(s.realtime().failsInRow()).isEqualTo(70);
        assertThat(s.alarms().failsInRow()).isEqualTo(70);
        assertThat(s.stats().failAt()).isNull();
        MineFacts g = s.mines().get(GJH);
        assertThat(g.offline()).isFalse(); // 不把"连不上库"改写成"矿离线"
        assertThat(g.ongoing()).hasSize(1); // 也不把进行中的报警清掉
        assertThat(g.sensors()).isEqualTo(1);
        // 连上以后清零
        src.failRealtime = false;
        tick();
        assertThat(snap.get().realtime().failsInRow()).isZero();
        assertThat(snap.get().realtime().errorKind()).isNull();
    }

    @Test
    void 增量出错_1_只记报警一类_实时照常() {
        normalData();
        c.realtimeCycle();
        src.alarmError = new DbException("sg", DbException.Kind.TIMEOUT, "陕甘库「报警增量」：ORA-01013");
        tick();
        DbSnapshot s = snap.get();
        assertThat(s.realtime().error()).isNull();
        assertThat(s.realtime().okAt()).isEqualTo(clock.instant());
        assertThat(s.alarms().errorKind()).isEqualTo(DbException.Kind.TIMEOUT);
        assertThat(s.reconcile().error()).isNull(); // 对账那份单独记
    }

    @Test
    void 增量落后2小时_1_不再增量_改做一次全量() {
        normalData();
        c.realtimeCycle();
        src.failRealtime = true;
        src.failFull = true;
        for (int i = 0; i < 6 * 130; i++) tick(); // 2 小时 10 分钟连不上（全量也连不上）
        src.failRealtime = false;
        src.failFull = false;
        src.calls.clear();
        for (int i = 0; i < 7 && src.calls.stream().noneMatch(x -> x.startsWith("full")); i++) tick();
        int fi = 0;
        while (!src.calls.get(fi).startsWith("full")) fi++;
        // 全量之前：只取实时，不拿两个多小时前的起点去取增量
        assertThat(src.calls.subList(0, fi)).allMatch(x -> x.equals("realtime since=-"));
        // 全量之后：增量从全量那一刻往回 30 分钟
        LocalDateTime since = LocalDateTime.parse(src.calls.get(fi + 1).substring("realtime since=".length()), DbTime.FMT);
        assertThat(since).isAfter(t("2026-12-10 23:15:00"));
        assertThat(snap.get().alarms().failsInRow()).isZero();
    }

    @Test
    void 全量失败时实时照常_最多每分钟再试一次全量() {
        normalData();
        src.failFull = true;
        c.realtimeCycle();
        DbSnapshot s = snap.get();
        assertThat(s.realtime().loaded()).isTrue();
        assertThat(s.alarms().loaded()).isFalse(); // 没载入：A5 要标出来，不能当 0 报警
        assertThat(s.reconcile().errorKind()).isEqualTo(DbException.Kind.TIMEOUT);
        assertThat(s.mines().get(GJH).events()).isNull();
        assertThat(src.calls).containsExactly("full from=2026-11-05 00:00:00", "realtime since=-");
        for (int i = 0; i < 5; i++) tick();
        assertThat(src.calls.stream().filter(x -> x.startsWith("full"))).hasSize(1);
        src.failFull = false;
        tick();
        assertThat(src.calls.stream().filter(x -> x.startsWith("full"))).hasSize(2);
        assertThat(snap.get().alarms().loaded()).isTrue();
        assertThat(snap.get().mines().get(GJH).events()).isEmpty();
    }

    @Test
    void 对账把增量漏掉的补上_库里删掉的也去掉() {
        normalData();
        src.full.add(alarm("1", SMOKE, "004", "2026-12-10 20:51:04", null, "x"));
        c.realtimeCycle();
        src.full.clear();
        src.full.add(alarm("1", SMOKE, "004", "2026-12-10 20:51:04", "2026-12-10 20:52:52", "x"));
        c.reconcile();
        assertThat(snap.get().mines().get(GJH).events()).singleElement().matches(AlarmEvent::ended);
    }

    @Test
    void 矿时钟慢_14_只要看到它在往前走就不算离线() {
        normalData();
        src.last.put(XINAN, t("2026-12-10 21:28:00")); // 新安的时钟慢了 12 分钟
        c.realtimeCycle();
        // 第一次没得比：按它自己的时间算，显示落后
        assertThat(snap.get().mines().get(XINAN).offline()).isTrue();
        tick(); // 下一次上传：往前走了 → 按库的时钟记"刚看到"
        MineFacts x = snap.get().mines().get(XINAN);
        assertThat(x.offline()).isFalse();
        assertThat(x.lastSeen()).isEqualTo(t("2026-12-10 21:40:40"));
        assertThat(x.lastUpload()).isEqualTo(t("2026-12-10 21:28:10"));
        // 真停了：10 分钟没往前走 → 离线
        for (int i = 0; i < 61; i++) {
            clock.plus(Duration.ofSeconds(10));
            src.last.computeIfPresent(GJH, (k, v) -> v.plusSeconds(10)); // 郭家河照常，新安停了
            c.realtimeCycle();
        }
        assertThat(snap.get().mines().get(XINAN).offline()).isTrue();
        assertThat(snap.get().mines().get(GJH).offline()).isFalse();
    }

    @Test
    void 补统计一小时一段_24_中途出错下次从断点接着补() {
        normalData();
        String co = code(XINAN, "0004", "A16TX02");
        src.sensors.add(sensor(XINAN, "0004", "A16TX02", "回风CO", 0.0, null, 0, t("2026-12-10 21:39:50"), 24.0));
        src.stats.add(stat(co, "2026-12-09 22:00:00", 3));
        src.stats.add(stat(co, "2026-12-10 21:30:00", 61));
        src.stats.add(stat(code(XINAN, "0003", "T1"), "2026-12-10 21:30:00", 25)); // 温度：不留
        c.realtimeCycle();
        src.calls.clear();
        src.failStatsFrom = t("2026-12-10 05:00:00");
        c.statsCycle();
        assertThat(snap.get().stats().loaded()).isFalse();
        assertThat(snap.get().stats().error()).isEqualTo("超时");
        assertThat(src.calls).hasSize(9); // 21:50、22:50 …… 04:50 八段成功，05:50 那段失败
        assertThat(src.calls.get(0)).isEqualTo("stats 2026-12-09 21:50:00 ~ 2026-12-09 22:50:00 气体"); // 库的时钟 21:40:30
        src.calls.clear();
        src.failStatsFrom = null;
        c.statsCycle();
        assertThat(src.calls.get(0)).isEqualTo("stats 2026-12-10 05:50:00 ~ 2026-12-10 06:50:00 气体"); // 从断点接着补
        assertThat(src.calls).hasSize(16);
        assertThat(src.calls.get(15)).isEqualTo("stats 2026-12-10 20:50:00 ~ 2026-12-10 21:45:30 气体");
        DbSnapshot s = snap.get();
        assertThat(s.stats().loaded()).isTrue();
        assertThat(s.mines().get(XINAN).coTrend().get(23)).isEqualTo(61.0);
        assertThat(s.mines().get(XINAN).coTrend().get(0)).isEqualTo(3.0);

        // 之后每 5 分钟只回看 60 分钟，取全部模拟量（统计判报警要用；曲线照样只留甲烷、CO）
        src.calls.clear();
        clock.plus(Duration.ofMinutes(5));
        c.statsCycle();
        assertThat(src.calls).containsExactly("stats 2026-12-10 20:45:30 ~ 2026-12-10 21:50:30");
    }

    @Test
    void 实时一轮把状态位记进历史_统计取数放开到全部模拟量() {
        normalData();
        String ch4 = code(GJH, "0001", "A1");
        src.sensors.add(sensor(GJH, "0001", "A1", "甲烷", 0.1, null, 0, t("2026-12-10 21:39:00"), 1.0));
        c.realtimeCycle();
        src.sensors.set(src.sensors.size() - 1, sensor(GJH, "0001", "A1", "甲烷", 2.0, null, Codes.ST_CALIBRATE, t("2026-12-10 21:39:50"), 1.0));
        clock.plus(Duration.ofSeconds(10));
        c.realtimeCycle();
        assertThat(c.statuses().current(ch4)).isEqualTo(Codes.ST_CALIBRATE);
        assertThat(c.statuses().bitSince(ch4, Codes.ST_CALIBRATE)).isEqualTo(t("2026-12-10 21:39:50"));
    }
}

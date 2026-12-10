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

/** 采集器的流程：先全量后增量、增量起点、某一类出错只记那一类、补统计分段、全量失败不每 10 秒重扫。 */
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
        String alarmError;
        boolean failRealtime, failFull;
        LocalDateTime failStatsFrom;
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
        public List<Stat> stats(LocalDateTime from, LocalDateTime to) {
            calls.add("stats " + DbTime.fmt(from) + " ~ " + DbTime.fmt(to));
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

    @Test
    void 第一轮先全量再实时_增量从全量那一刻往回30分钟() {
        normalData();
        src.full.add(alarm("1", SMOKE, "004", "2026-12-10 20:51:04", "2026-12-10 20:52:52", "x"));
        c.realtimeCycle();
        assertThat(src.calls).containsExactly("full from=2026-11-05 00:00:00", "realtime since=2026-12-10 21:10:30");
        DbSnapshot s = snap.get();
        assertThat(s.realtime().loaded()).isTrue();
        assertThat(s.alarms().loaded()).isTrue();
        assertThat(s.now()).isEqualTo(t("2026-12-10 21:40:30")); // 库的时钟
        assertThat(s.mines().get(GJH).events()).hasSize(1);

        // 第二轮：报警开始了；增量起点 = 上一轮库的时钟 − 30 分钟
        clock.plus(Duration.ofSeconds(10));
        src.sensors.set(0, sensor(GJH, "1008", "0320408D", "烟雾", null, "004", 128, t("2026-12-10 21:40:35"), null));
        src.changes.add(alarm("2", SMOKE, "004", "2026-12-10 21:40:20", null, "2026-12-10 21:40:21"));
        c.realtimeCycle();
        assertThat(src.calls.get(2)).isEqualTo("realtime since=2026-12-10 21:10:30");
        assertThat(snap.get().mines().get(GJH).ongoing()).hasSize(1);
        clock.plus(Duration.ofSeconds(10));
        c.realtimeCycle();
        assertThat(src.calls.get(3)).isEqualTo("realtime since=2026-12-10 21:10:40");
    }

    @Test
    void 实时失败_保留上一轮的数_实时和报警都记失败_统计不受影响() {
        normalData();
        c.realtimeCycle();
        long v = snap.get().version();
        clock.plus(Duration.ofSeconds(10));
        src.failRealtime = true;
        c.realtimeCycle();
        DbSnapshot s = snap.get();
        assertThat(s.version()).isGreaterThan(v);
        assertThat(s.realtime().loaded()).isTrue();
        assertThat(s.realtime().error()).isEqualTo("连不上");
        assertThat(s.realtime().okAt()).isBefore(s.realtime().failAt());
        assertThat(s.alarms().error()).isEqualTo("连不上");
        assertThat(s.stats().failAt()).isNull();
        assertThat(s.mines().get(GJH).sensors()).isEqualTo(1); // 还是上一轮的
        // 库连不上的时候"现在"照样往前走（按上次量到的库时钟差）
        assertThat(s.now()).isEqualTo(t("2026-12-10 21:40:40"));
    }

    @Test
    void 报警表出错只记报警一类() {
        normalData();
        c.realtimeCycle();
        src.alarmError = "陕甘库看不到今年的报警表 SENSOR_ALARM_2026";
        clock.plus(Duration.ofSeconds(10));
        c.realtimeCycle();
        DbSnapshot s = snap.get();
        assertThat(s.realtime().error()).isNull();
        assertThat(s.alarms().error()).contains("SENSOR_ALARM_2026");
    }

    @Test
    void 全量失败时实时照常_最多每分钟再试一次全量() {
        normalData();
        src.failFull = true;
        c.realtimeCycle();
        DbSnapshot s = snap.get();
        assertThat(s.realtime().loaded()).isTrue();
        assertThat(s.alarms().loaded()).isFalse(); // 没载入：A5 要标出来，不能当 0 报警
        assertThat(s.mines().get(GJH).events()).isEmpty();
        assertThat(src.calls).containsExactly("full from=2026-11-05 00:00:00", "realtime since=-");
        for (int i = 0; i < 5; i++) {
            clock.plus(Duration.ofSeconds(10));
            c.realtimeCycle();
        }
        assertThat(src.calls.stream().filter(x -> x.startsWith("full"))).hasSize(1);
        clock.plus(Duration.ofSeconds(10));
        src.failFull = false;
        c.realtimeCycle();
        assertThat(src.calls.stream().filter(x -> x.startsWith("full"))).hasSize(2);
        assertThat(snap.get().alarms().loaded()).isTrue();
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
    void 补统计一段一段查_中途出错下次从头补() {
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
        assertThat(src.calls.get(0)).isEqualTo("stats 2026-12-09 21:50:00 ~ 2026-12-09 23:50:00"); // 库的时钟 21:40:30
        src.calls.clear();
        src.failStatsFrom = null;
        c.statsCycle();
        assertThat(src.calls).hasSize(12);
        assertThat(src.calls.get(0)).isEqualTo("stats 2026-12-09 21:50:00 ~ 2026-12-09 23:50:00");
        assertThat(src.calls.get(11)).isEqualTo("stats 2026-12-10 19:50:00 ~ 2026-12-10 21:45:30");
        DbSnapshot s = snap.get();
        assertThat(s.stats().loaded()).isTrue();
        assertThat(s.mines().get(XINAN).coTrend().get(23)).isEqualTo(61.0);
        assertThat(s.mines().get(XINAN).coTrend().get(0)).isEqualTo(3.0);

        // 之后每 5 分钟只回看 60 分钟
        src.calls.clear();
        clock.plus(Duration.ofMinutes(5));
        c.statsCycle();
        assertThat(src.calls).containsExactly("stats 2026-12-10 20:45:30 ~ 2026-12-10 21:50:30");
    }
}

package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.XINAN;
import static com.xkjt.aqjk.screen.Fx.code;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.screen.DbCollectorTest.FakeSource;
import com.xkjt.aqjk.screen.DbCollectorTest.TestClock;
import com.xkjt.aqjk.screen.Rows.Monitor;
import com.xkjt.aqjk.screen.Rows.Reading;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;

/**
 * 单矿离线恢复补算与郭家河跨零点日表溢写补偿单元测试。
 */
class MineRecoveryTest {

    @TempDir Path dir;

    private static Sensor ch4(String code, String mine, String addr, double val, LocalDateTime at) {
        return new Sensor(code, mine, mine + "-S1", "0001", addr, 1.0, "%", val, null, null, 0, at, null, null,
                null, 0.8, null, null, "MN");
    }

    @Test
    void 单矿断传恢复后延迟5分钟自动补算_恢复气体曲线与漏掉的平台报警且任务落盘() {
        try (LocalDb localDb = LocalDb.open(dir.resolve("recovery.db"))) {
            LocalDateTime t0 = t("2026-12-11 10:00:00");
            TestClock clock = new TestClock(t0);
            FakeSource src = new FakeSource(clock);
            src.skew = Duration.ZERO;

            String ch4Code = code(XINAN, "0001", "01");
            String gjhCode = code(GJH, "0001", "01");
            src.sensors = List.of(
                    ch4(ch4Code, XINAN, "1101采面回风", 0.2, t0),
                    ch4(gjhCode, GJH, "1305回风", 0.1, t0));
            src.last.put(XINAN, t0);
            src.last.put(GJH, t0);

            CollectProperties cp = CollectProperties.defaults();
            DetectProperties dp = DetectProperties.defaults();
            DerivedAlarmStore derivedStore = new DerivedAlarmStore(localDb, dp.ruleVersion());
            MineRecoveryStore recoveryStore = new MineRecoveryStore(localDb);
            AtomicReference<DbSnapshot> snap = new AtomicReference<>();

            DbCollector c = new DbCollector("sg", "陕甘", Fx.SG_MINES, src, Fx.rules(), cp, dp,
                    derivedStore, recoveryStore, clock, Runnable::run, snap::set);
            // 先写好水位并完成 24 小时统计初始载入，模拟正常运行态
            derivedStore.saveWatermark("sg", t0, clock.millis(), null, clock.millis());
            c.realtimeCycle();
            c.statsCycle();
            assertThat(c.pendingRecoveries()).isEmpty();

            // 推进 25 分钟：郭家河一直正常上传，新安断传 25 分钟（超过 10 分钟离线阈值）
            for (int m = 1; m <= 25; m++) {
                clock.plus(Duration.ofMinutes(1));
                LocalDateTime now = src.dbNow();
                src.last.put(GJH, now);
                src.sensors = List.of(
                        ch4(ch4Code, XINAN, "1101采面回风", 0.2, t0),
                        ch4(gjhCode, GJH, "1305回风", 0.1, now));
                c.realtimeCycle();
            }

            // 第 26 分钟：新安恢复上传；应登记单矿补算任务（延迟 5 分钟执行，不立刻补算）
            clock.plus(Duration.ofMinutes(1));
            LocalDateTime recoveredAt = src.dbNow();
            src.last.put(XINAN, recoveredAt);
            src.last.put(GJH, recoveredAt);
            src.sensors = List.of(
                    ch4(ch4Code, XINAN, "1101采面回风", 0.2, recoveredAt),
                    ch4(gjhCode, GJH, "1305回风", 0.1, recoveredAt));
            c.realtimeCycle();

            List<MineRecoveryStore.Task> queued = recoveryStore.list("sg");
            assertThat(queued).hasSize(1);
            assertThat(queued.get(0).mineCode()).isEqualTo(XINAN);
            assertThat(queued.get(0).from()).isEqualTo(t0);
            assertThat(queued.get(0).to()).isEqualTo(recoveredAt);

            // 模拟新安在停传期间发生过一次短时超限（10:12 升至 1.25%，10:15 恢复至 0.20%）并补传了 5 分钟气体统计
            src.monitor = List.of(
                    new Monitor(ch4Code, t("2026-12-11 10:12:00"), 0, "1.25"),
                    new Monitor(ch4Code, t("2026-12-11 10:15:00"), 0, "0.20"));
            src.stats = List.of(new Stat(ch4Code, XINAN, t("2026-12-11 10:10:00"), t("2026-12-11 10:15:00"), 1.25));

            // 按正常 1 分钟节奏推进 5 分钟（满 5 分钟后自动触发单矿补算，且不触发全库停机补算）
            for (int m = 1; m <= 5; m++) {
                clock.plus(Duration.ofMinutes(1));
                LocalDateTime runAt = src.dbNow();
                src.last.put(XINAN, runAt);
                src.last.put(GJH, runAt);
                src.sensors = List.of(
                        ch4(ch4Code, XINAN, "1101采面回风", 0.2, runAt),
                        ch4(gjhCode, GJH, "1305回风", 0.1, runAt));
                c.realtimeCycle();
            }

            // 任务已完成清除，且断传期间的平台报警已写入本地库并进入快照统计
            assertThat(recoveryStore.list("sg")).isEmpty();
            List<RealtimeDetector.Derived> saved = derivedStore.loadSince("sg", t0.minusHours(1), Fx.rules());
            assertThat(saved).anySatisfy(d -> {
                assertThat(d.sensor).isEqualTo(ch4Code);
                assertThat(d.backfilled).isTrue();
                assertThat(d.peak).isEqualTo(1.25);
            });
            MineFacts xinanFacts = snap.get().mines().get(XINAN);
            assertThat(xinanFacts).isNotNull();
            assertThat(xinanFacts.ch4Trend()).contains(1.25);
        }
    }

    @Test
    void 郭家河跨零点溢写窗口计算与去重归并() {
        assertThat(OracleSource.isGuojiaheSensor("6103010066050101000101")).isTrue();
        assertThat(OracleSource.isGuojiaheSensor("6208230092010101000101")).isFalse();

        // 跨越 12-13 零点：窗口应包含 12-13 00:00:00～00:30:00（查 12-12 前一日表）
        List<OracleSource.MidnightWindow> wins = OracleSource.midnightWindows(
                LocalDateTime.of(2026, 12, 12, 23, 45, 0),
                LocalDateTime.of(2026, 12, 13, 1, 15, 0));
        assertThat(wins).hasSize(1);
        assertThat(wins.get(0).prevDay()).isEqualTo(LocalDate.of(2026, 12, 12));
        assertThat(wins.get(0).from()).isEqualTo(LocalDateTime.of(2026, 12, 13, 0, 0, 0));
        assertThat(wins.get(0).to()).isEqualTo(LocalDateTime.of(2026, 12, 13, 0, 30, 0));

        // 仅在白天查询：不触发跨零点补偿
        assertThat(OracleSource.midnightWindows(
                LocalDateTime.of(2026, 12, 13, 9, 0, 0),
                LocalDateTime.of(2026, 12, 13, 12, 0, 0))).isEmpty();

        // 归并去重并保持时间升序
        Reading r1 = new Reading(LocalDateTime.of(2026, 12, 13, 0, 2, 10), 0, "0.18");
        Reading r2 = new Reading(LocalDateTime.of(2026, 12, 13, 0, 5, 0), 0, "0.21");
        Reading r3 = new Reading(LocalDateTime.of(2026, 12, 13, 0, 10, 0), 0, "0.19");
        List<Reading> merged = OracleSource.mergeReadings(List.of(r2, r3), List.of(r1, r2));
        assertThat(merged).containsExactly(r1, r2, r3);
    }
}

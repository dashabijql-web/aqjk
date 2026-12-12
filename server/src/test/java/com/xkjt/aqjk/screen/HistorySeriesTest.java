package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.HistorySeries.Sample;

class HistorySeriesTest {
    private static final LocalDateTime T = Fx.t("2026-11-30 12:00:00");
    private final HistorySeries series = new HistorySeries();

    private void add(int offset, double value, int status) {
        series.add(new Sample(T.plusSeconds(offset), value, null, null, status, null, false));
    }

    @Test
    void extremaPerTimeBucketPreserveMinBandAndMax() {
        for (int i = 0; i < 8640; i++) {
            series.add(new Sample(T.plusMinutes(5L * i), i == 65 ? 10.0 : 2.0, i == 69 ? -5.0 : 1.0, 1.5, null, null, false));
        }
        var s = series.build(T, T.plusDays(30), true, true);
        assertThat(s.rows()).hasSize(8640);
        assertThat(s.plot()).isSorted().doesNotHaveDuplicates().hasSizeLessThanOrEqualTo(1600).contains(65, 69);
    }

    @Test
    void onlyChangesAndGapsOnSwitch() {
        add(0, 0, 0);
        add(60, 0, 0);
        add(960, 0, 0);
        add(1861, 0, 0);
        add(1921, 1, 0);
        add(1981, 1, 128);
        add(2041, 1, 0);
        var s = series.build(T, T.plusDays(1), false, false);
        assertThat(s.rows()).hasSize(5);
        assertThat(s.rows().get(0).until()).isEqualTo(DbTime.fmt(T.plusSeconds(960)));
        assertThat(s.rows()).extracting(HistoryView.Row::segment).containsExactly(0, 1, 1, 2, 3);
        assertThat(s.rows().get(3).missing()).isTrue();
        assertThat(s.plot()).isNull();
    }

    @Test
    void sameTimeNeverPickWinnerAndEndIsExclusive() {
        add(2, 1, 4);
        add(1, 1, 0);
        add(1, 1, 0);
        add(1, 2, 0);
        add(1, 1, 0);
        add(3, 2, 0);
        var s = series.build(T, T.plusSeconds(3), true, false);
        assertThat(s.rows()).hasSize(2);
        assertThat(s.rows().get(0).value()).isNull();
        assertThat(s.rows().get(1).calibration()).isTrue();
        assertThat(s.conflicts()).isEqualTo(1);
        assertThat(s.duplicates()).isEqualTo(3);
    }

    @Test
    void twoThousandSamplesRemainIntact() {
        for (int i = 0; i < 2000; i++) add(i, i, 0);
        assertThat(series.build(T, T.plusHours(1), true, false).plot()).isNull();
        add(2000, 4000, 0);
        assertThat(series.build(T, T.plusHours(1), true, false).plot()).contains(2000);
    }

    @Test
    void openWithoutCurrentEvidenceIsNotActive() {
        var e = new AlarmEvent("key", "mine", "code", "0001", SensorKind.CH4, "001", T, null, false, null, null, 1.5, 1.0);
        assertThat(HistoryEvents.overlaps(e, Set.of(), T.plusHours(1), T.plusDays(1))).isFalse();
        assertThat(HistoryEvents.overlaps(e, Set.of("key"), T.plusHours(1), T.plusDays(1))).isTrue();
        assertThat(HistoryEvents.overlaps(e, Set.of(), T, T.plusDays(1))).isTrue();
        assertThat(HistoryEvents.overlaps(e, Set.of("key"), T.minusHours(1), T)).isFalse();
    }

    @Test void 玉华统计前后跨月_两个极值同段才移_保留原标注_其他矿不动() {
        var at = Fx.t("2026-12-01 00:00:00");
        var shifted = new Rows.Stat("s","m",at,at.plusMinutes(5),3d,at.minusSeconds(1),1d,at.minusMinutes(5),2d);
        assertThat(PointHistory.statistic(shifted,false).time()).isEqualTo(at);
        series.add(PointHistory.statistic(shifted,true));
        var row = series.build(at.minusDays(2),at,true,true).rows().get(0);
        assertThat(row.time()).isEqualTo("2026-11-30 23:55:00");
        assertThat(row.reportedTime()).isEqualTo(DbTime.fmt(at));
        var fixed = new Rows.Stat("s","m",at,at.plusMinutes(5),3d,at,1d,at.plusSeconds(299),2d);
        assertThat(PointHistory.statistic(fixed,true).time()).isEqualTo(at);
        assertThat(PointHistory.statistic(fixed,true).reported()).isNull();
        var mixed = new Rows.Stat("s","m",at,at.plusMinutes(5),3d,at,1d,at.minusSeconds(1),2d);
        assertThat(PointHistory.statistic(mixed,true).missing()).isTrue();
    }
}

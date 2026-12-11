package com.xkjt.aqjk.screen;

import static com.xkjt.aqjk.screen.Fx.GJH;
import static com.xkjt.aqjk.screen.Fx.sensor;
import static com.xkjt.aqjk.screen.Fx.t;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** 状态位历史（计划"实时值判出的报警也算"3.4）：标校位挂了多久、一段时间里出现过哪些位、内存覆盖不到时交给日表。 */
class StatusHistoryTest {

    private static final String CH4 = Fx.code(GJH, "0001", "A1");
    private static final int CAL = Codes.ST_CALIBRATE;

    private final StatusHistory h = new StatusHistory();

    private void see(String time, int status) {
        h.observe(List.of(sensor(GJH, "0001", "A1", "甲烷", 0.1, null, status, t(time), 1.0)));
    }

    @Test
    void 看着它开始标校_知道从几点起() {
        see("2026-12-11 10:00:00", 0);
        see("2026-12-11 10:05:00", CAL);
        see("2026-12-11 10:06:00", CAL);
        assertThat(h.bitSince(CH4, CAL)).isEqualTo(t("2026-12-11 10:05:00"));
        assertThat(h.current(CH4)).isEqualTo(CAL);
        see("2026-12-11 10:07:00", CAL | Codes.ST_OVER); // 标校中又带上超限位：标校这一段没断
        see("2026-12-11 10:08:00", CAL);
        assertThat(h.bitSince(CH4, CAL)).isEqualTo(t("2026-12-11 10:05:00"));
        see("2026-12-11 10:09:00", 0);
        assertThat(h.bitSince(CH4, CAL)).as("标校完了").isNull();
    }

    @Test
    void 启动时它已经在标校_起点不知道_交给日表() {
        see("2026-12-11 10:00:00", CAL);
        see("2026-12-11 10:01:00", CAL);
        assertThat(h.bitSince(CH4, CAL)).isNull();
        see("2026-12-11 10:20:00", 0);
        see("2026-12-11 10:30:00", CAL);
        assertThat(h.bitSince(CH4, CAL)).isEqualTo(t("2026-12-11 10:30:00"));
    }

    @Test
    void 清掉90分钟前的_留下那时正处在的状态() {
        see("2026-12-11 08:00:00", 0);
        see("2026-12-11 08:30:00", CAL); // 标校 2 小时还没完（挂住了）
        see("2026-12-11 10:30:00", CAL);
        h.prune(t("2026-12-11 09:00:00"));
        assertThat(h.bitSince(CH4, CAL)).as("08:30 那一下留着，起点还知道").isEqualTo(t("2026-12-11 08:30:00"));
        assertThat(h.bitsIn(CH4, t("2026-12-11 09:30:00"), t("2026-12-11 09:35:00"))).isEqualTo(CAL);

        StatusHistory h2 = new StatusHistory();
        h2.observe(List.of(sensor(GJH, "0001", "A1", "甲烷", 0.1, null, CAL, t("2026-12-11 08:30:00"), 1.0)));
        h2.observe(List.of(sensor(GJH, "0001", "A1", "甲烷", 0.1, null, CAL, t("2026-12-11 10:30:00"), 1.0)));
        h2.prune(t("2026-12-11 09:00:00"));
        assertThat(h2.bitSince(CH4, CAL)).as("第一次看到就在标校，清过以后照样不知道起点").isNull();
    }

    @Test
    void 一段时间里出现过的位_覆盖不到的返回空() {
        see("2026-12-11 10:00:00", 0);
        see("2026-12-11 10:05:00", CAL);
        see("2026-12-11 10:08:00", 0);
        see("2026-12-11 10:10:00", Codes.ST_SENSOR_FAULT);
        assertThat(h.bitsIn(CH4, t("2026-12-11 10:06:00"), t("2026-12-11 10:07:00"))).as("10:06 正在标校").isEqualTo(CAL);
        assertThat(h.bitsIn(CH4, t("2026-12-11 10:00:00"), t("2026-12-11 10:04:59"))).isZero();
        assertThat(h.bitsIn(CH4, t("2026-12-11 10:04:00"), t("2026-12-11 10:12:00"))).isEqualTo(CAL | Codes.ST_SENSOR_FAULT);
        assertThat(h.bitsIn(CH4, t("2026-12-11 09:55:00"), t("2026-12-11 10:01:00"))).as("10:00 才第一次看到").isNull();
        assertThat(h.bitsIn(Fx.code(GJH, "0001", "ZZ"), t("2026-12-11 10:00:00"), t("2026-12-11 10:01:00"))).isNull();
    }

    @Test
    void 时间往回走_记在上一下后面_删了的测点不再记() {
        see("2026-12-11 10:00:00", 0);
        see("2026-12-11 09:59:00", CAL); // 矿上把钟往回拨了
        assertThat(h.current(CH4)).isEqualTo(CAL);
        assertThat(h.bitSince(CH4, CAL)).isEqualTo(t("2026-12-11 10:00:01"));
        assertThat(h.bitsIn(CH4, t("2026-12-11 10:00:00"), t("2026-12-11 10:00:00"))).as("10:00 那一下还是 0").isZero();
        h.observe(List.of());
        assertThat(h.size()).isZero();
        assertThat(h.current(CH4)).isNull();
    }
}

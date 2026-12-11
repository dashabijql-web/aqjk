package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import com.xkjt.aqjk.config.AqjkProperties.LocalFan;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.config.AqjkProperties.Rules;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.Rows.Alarm;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Stat;

/** 测试用的现成数据：规则和 application.yml 一样，矿用真实编码，测点编码照标准拼。 */
final class Fx {

    static final String XINAN = "620823009201";
    static final String GJH = "610301006605";
    static final String YUHUA = "141026014453";

    static final List<Mine> SG_MINES = List.of(new Mine(GJH, "郭家河", "sg", "sg", null), new Mine(XINAN, "新安", "sg", "sg", null));
    static final List<Mine> TG_MINES = List.of(new Mine(YUHUA, "玉华", "tg", "tg", null));

    private Fx() {}

    static Rules rawRules() {
        return new Rules(List.of("0001", "0011", "0043"), Map.of(YUHUA, List.of("0044")), List.of("0004"), List.of("管道", "管路", "埋管"),
                new LocalFan("1004", List.of("局部通风", "局扇", "主扇", "备扇", "主风机", "备风机"), List.of("压风机")), 30,
                List.of("0012"), List.of("0003"), List.of("电机"), List.of("1001"), List.of("1010"), List.of("馈电", "风筒", "调试"), 10);
    }

    static SensorRules rules() {
        return new SensorRules(rawRules());
    }

    static LocalDateTime t(String s) {
        return LocalDateTime.parse(s, DbTime.FMT);
    }

    /** 测点编码：矿 12 位 + 01 + MN/KG + 类型 4 位 + 尾巴。 */
    static String code(String mine, String type, String tail) {
        return mine + "01" + (type.startsWith("0") ? "MN" : "KG") + type + tail;
    }

    static Sensor sensor(String mine, String type, String tail, String address, Double value, String warn, int status,
            LocalDateTime valueTime, Double alarmMax) {
        return new Sensor(code(mine, type, tail), mine, mine + "-S1", type, address, alarmMax, null, value, null, warn, status,
                valueTime, null, null, null, null, null, null, "MN");
    }

    /** 开关量测点：读数 other（"0" / "1"），这个测点自己的文字 onDes / offDes。 */
    static Sensor switchSensor(String mine, String type, String tail, String address, String other, String warn, int status,
            LocalDateTime valueTime, String onDes, String offDes) {
        return new Sensor(code(mine, type, tail), mine, mine + "-S1", type, address, null, null, null, other, warn, status, valueTime,
                onDes, offDes, null, null, null, null, "KG");
    }

    static Alarm alarm(String id, String sensorCode, String type, String start, String end, String updated, Double max) {
        Alarm a = alarm(id, sensorCode, type, start, end, updated);
        return new Alarm(a.id(), a.sensor(), a.mine(), a.address(), a.unit(), a.type(), a.start(), a.end(), a.ended(), max, a.updated());
    }

    static Alarm alarm(String id, String sensorCode, String type, String start, String end, String updated) {
        String mine = sensorCode.substring(0, 12);
        return new Alarm(id, sensorCode, mine, "地址" + id, null, type, t(start), end == null ? null : t(end), end != null, null,
                updated);
    }

    static Stat stat(String sensorCode, String start, double max) {
        LocalDateTime s = t(start);
        return new Stat(sensorCode, sensorCode.substring(0, 12), s, s.plusMinutes(5), max);
    }
}

package com.xkjt.aqjk.screen;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.ScreenView.PartView;

/** 单矿详情。points 为 null 表示实时表还没载入，空列表才是没有有效测点。 */
public record MinePoints(String mineCode, String updateTime, Boolean offline, PartView realtime, PartView alarms, List<Point> points,
        List<StationStatus> stations, Map<String, List<HistoryView.Event>> historyEvents) {
    /** online 是首页的“有数据”口径；即使在线，报断线、超量程等时也不能把原始值当作当前读数。 */
    public record Point(String code, String station, String type, String name, String kind, String address,
            boolean analog, String unit, Double alarmMin, Double alarmMax, Double cutoffMax, String alarmText,
            String valueTime, boolean online, String unavailable, boolean calibrationWindow, Double value, String text,
            String level, String event, Integer status, Double switchValue, String relate) {
        public Point(String code, String station, String type, String name, String kind, String address,
                boolean analog, String unit, Double alarmMin, Double alarmMax, Double cutoffMax, String alarmText,
                String valueTime, boolean online, String unavailable, boolean calibrationWindow, Double value, String text,
                String level, String event, Integer status, Double switchValue) {
            this(code, station, type, name, kind, address, analog, unit, alarmMin, alarmMax, cutoffMax, alarmText,
                    valueTime, online, unavailable, calibrationWindow, value, text, level, event, status, switchValue, null);
        }
    }

    static Point point(Sensor s, SensorRules rules, SensorKind kind, boolean offline, boolean online,
            boolean calibrationWindow, LiveAlarm live) {
        boolean analog = SensorTypes.analog(s.type());
        String reason = unavailable(s, offline, online, live);
        String text = !analog && reason == null ? SensorTypes.stateText(s.type(), s.other()) : null;
        if (!analog && reason == null && text == null) text = s.other();
        if (offline) live = null;
        return new Point(s.code(), s.station(), s.type(), SensorTypes.name(s.type(), kind), kind == null ? null : kind.key,
                s.address(), analog, SensorTypes.unit(s.unit(), s.type(), kind),
                analog && RealtimeDetector.lowEnabled(rules, s) ? s.alarmMin() : null,
                analog && RealtimeDetector.positive(s.alarmMax()) ? s.alarmMax() : null,
                analog && RealtimeDetector.positive(s.cutoffMax()) ? s.cutoffMax() : null,
                analog ? null : SensorTypes.alarmText(s.type()), s.valueTime() == null ? null : DbTime.fmt(s.valueTime()),
                online, reason, calibrationWindow, analog && reason == null ? s.value() : null, text,
                live == null ? null : live.event().level().name().toLowerCase(Locale.ROOT),
                live == null ? null : Codes.typeName(live.event().type(), s.type()), s.status(),
                !analog && reason == null ? OracleSource.parse(s.other()) : null, s.relate());
    }

    private static String unavailable(Sensor s, boolean offline, boolean online, LiveAlarm live) {
        if (offline) return "矿井离线";
        if ((s.status() & Codes.ST_STATION_FAULT) != 0) return "分站故障";
        if ((s.status() & Codes.ST_PAUSED) != 0) return "暂停";
        if ((s.status() & Codes.ST_NO_PATROL) != 0) return "不巡检";
        if ((s.status() & Codes.ST_SENSOR_FAULT) != 0) return "传感器故障";
        if ((s.status() & Codes.ST_OVER_RANGE) != 0) return "超量程";
        if (SnapshotBuilder.broken(s)) return Codes.typeName(s.warn(), s.type());
        if (s.valueTime() == null) return "未收数据";
        if (!online) return "数据过期";
        if (live != null && live.readingLost()) return "读数中断";
        if (SensorTypes.analog(s.type()) ? s.value() == null : s.other() == null || s.other().isBlank()) return "读数缺失";
        return null;
    }
}

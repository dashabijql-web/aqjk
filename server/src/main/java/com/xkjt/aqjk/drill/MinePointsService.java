package com.xkjt.aqjk.drill;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.AlarmEvent;
import com.xkjt.aqjk.screen.Codes;
import com.xkjt.aqjk.screen.DbSnapshot;
import com.xkjt.aqjk.screen.MineFacts;
import com.xkjt.aqjk.screen.MineFacts.GasAt;
import com.xkjt.aqjk.screen.MineFacts.KindCount;
import com.xkjt.aqjk.screen.MineFacts.LiveAlarm;
import com.xkjt.aqjk.screen.MineFacts.TrendPeak;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.Rows.Station;
import com.xkjt.aqjk.screen.ScreenCache;
import com.xkjt.aqjk.screen.SensorKind;
import com.xkjt.aqjk.screen.SensorRules;
import com.xkjt.aqjk.screen.SensorTypes;

/**
 * D 单矿页后端服务（{@code GET /api/mines/{code}/points}）：
 * 全量从 {@link ScreenCache} 内存快照读取，点击单矿零 Oracle 查库开销。
 */
@Service
public class MinePointsService {

    /** 传感器类型优先排序表（重点气体与通风排前，其余按测点数降序）。 */
    private static final List<String> TYPE_ORDER = List.of(
            "0001", "0011", "0043", "0044", "0004", "0012", "0002", "0003",
            "1001", "1010", "1002", "1003", "1004", "1005", "1006", "4002");

    private final ScreenCache cache;

    public MinePointsService(ScreenCache cache) {
        this.cache = cache;
    }

    public record MineSummary(String code, String name, String fullName, String region, String db,
            boolean offline, boolean realtimeLoaded, boolean alarmsLoaded, String dataTime, String lastSeen, String lastUpload,
            int sensorsTotal, int sensorsOnline, int stationsTotal, int stationsAbnormal,
            int ongoingAlarms, int ongoingFaults, GasAt ch4At, GasAt coAt,
            List<Double> ch4Trend, List<Double> coTrend, List<TrendPeak> ch4TrendPeaks, List<TrendPeak> coTrendPeaks,
            List<KindCount> kinds) {}

    public record StationItem(String code, String address, String commStatus, String commName,
            String powerStatus, String powerName, String state, int sensorCount, int onlineCount, int alarmCount,
            String valueTime) {}

    public record TypeGroup(String type, String name, boolean analog, int total, int online, int alarming, int faulty) {}

    public record MineReportView(String reason, String handle, String addTime, String addPeople) {}

    public record MineAlarmItem(String key, String sensor, String sensorType, String sensorTypeName, String address,
            String type, String typeName, String level, String start, String end, boolean ended, Long durationSeconds,
            Double value, Double alarmValue, String unit, boolean low, String source, boolean unreported,
            int repeatCount, boolean estimated, boolean readingLost, String recoveredSince, String closeReason,
            List<String> companions, MineReportView report) {}

    public record PointItem(String code, String station, String type, String typeName, boolean analog, String address,
            String unit, Double value, String other, String stateText, String valueTime, boolean online,
            int statusBits, String statusState, String statusLabel, boolean calibrating, boolean faulty, boolean alarming,
            String alarmType, String alarmTypeName, Double alarmMax, Double alarmMin, Double disAlarmMax,
            Double cutoffMax, Double recoverMax, MineAlarmItem ongoingAlarm) {}

    public record MinePointsView(MineSummary mine, List<StationItem> stations, List<TypeGroup> typeGroups,
            List<PointItem> points, List<MineAlarmItem> ongoing, List<MineAlarmItem> recentEnded) {}

    /** 按已授权的单个矿构建单矿页完整视图（纯内存计算）。 */
    public Optional<MinePointsView> getMinePoints(AuthorizedMines scope, String mineCode) {
        List<DbSnapshot> snaps = cache.snapshots(scope);
        for (DbSnapshot snap : snaps) {
            MineFacts mf = snap.mines().get(mineCode);
            if (mf != null) {
                return Optional.of(project(snap, mf, cache.rules()));
            }
        }
        return Optional.empty();
    }

    /** 纯投影方法（单测直接调用，无需 Spring 上下文）。 */
    public static MinePointsView project(DbSnapshot snap, MineFacts mf, SensorRules rules) {
        LocalDateTime now = snap.now();
        Map<String, LiveAlarm> liveBySensor = new HashMap<>();
        if (mf.ongoing() != null) {
            for (LiveAlarm la : mf.ongoing()) {
                liveBySensor.merge(la.event().sensor(), la, (a, b) ->
                        b.event().isPairFan() || (b.event().level() == Codes.Level.ALARM && a.event().level() != Codes.Level.ALARM) ? b : a);
            }
        }

        // 构造全部有效测点列表与分组统计
        List<PointItem> points = new ArrayList<>(mf.pointRows().size());
        Map<String, int[]> stationStats = new HashMap<>(); // [total, online, alarm]
        Map<String, int[]> typeStats = new LinkedHashMap<>(); // [total, online, alarm, fault]
        Map<String, String> typeNames = new HashMap<>();
        Map<String, Boolean> typeAnalog = new HashMap<>();

        for (Sensor s : mf.pointRows()) {
            SensorKind gas = rules.envGas(mf.code(), s.type(), s.address());
            String typeName = SensorTypes.name(s.type(), gas);
            boolean analog = "MN".equals(s.valueType()) || SensorTypes.analog(s.type());
            String unit = SensorTypes.unit(s.unit(), s.type(), gas);
            String stateText = analog ? null : SensorTypes.stateText(s.type(), s.other());
            boolean online = !mf.offline() && isOnline(s, now, rules);
            boolean calibrating = (s.status() & Codes.ST_CALIBRATE) != 0;
            boolean faulty = (s.status() & Codes.ST_NOT_REAL) != 0 || Codes.T_BREAK.equals(s.warn())
                    || Codes.T_STATION_POWER.equals(s.warn()) || Codes.T_STATION_DOWN.equals(s.warn());
            LiveAlarm la = liveBySensor.get(s.code());
            boolean alarming = la != null && la.event().level() == Codes.Level.ALARM;
            boolean liveFault = la != null && la.event().level() == Codes.Level.FAULT;

            String statusState;
            String statusLabel;
            if (alarming) {
                statusState = "alarm";
                statusLabel = SensorTypes.eventTypeName(la.event());
            } else if (liveFault || faulty) {
                statusState = "fault";
                statusLabel = liveFault ? SensorTypes.eventTypeName(la.event()) : faultBitName(s.status());
            } else if (calibrating) {
                statusState = "calibrate";
                statusLabel = "标校中";
            } else if (!online) {
                statusState = "offline";
                statusLabel = mf.offline() ? "矿离线" : "无近期数据";
            } else {
                statusState = "normal";
                statusLabel = "正常";
            }

            MineAlarmItem ongoingItem = la == null ? null : toLiveItem(la, now);
            points.add(new PointItem(
                    s.code(), s.station(), s.type(), typeName, analog, s.address(), unit,
                    s.value(), s.other(), stateText, fmt(s.valueTime()), online,
                    s.status(), statusState, statusLabel, calibrating, faulty || liveFault, alarming,
                    la != null ? la.event().type() : null, la != null ? SensorTypes.eventTypeName(la.event()) : null,
                    s.alarmMax(), s.alarmMin(), s.disAlarmMax(), s.cutoffMax(), s.recoverMax(), ongoingItem));

            String stKey = s.station() == null ? "UNKNOWN" : s.station();
            int[] stCnt = stationStats.computeIfAbsent(stKey, k -> new int[3]);
            stCnt[0]++;
            if (online) stCnt[1]++;
            if (alarming) stCnt[2]++;

            String tKey = s.type() == null ? "0000" : s.type();
            typeNames.putIfAbsent(tKey, typeName);
            typeAnalog.putIfAbsent(tKey, analog);
            int[] tCnt = typeStats.computeIfAbsent(tKey, k -> new int[4]);
            tCnt[0]++;
            if (online) tCnt[1]++;
            if (alarming) tCnt[2]++;
            if (faulty || liveFault) tCnt[3]++;
        }

        // 排序：报警 > 故障 > 离线 > 标校 > 正常，再按类型优先级，同类型模拟量按当前读数从高到低（有数值变化的排最前）
        points.sort(Comparator.comparingInt((PointItem p) -> stateRank(p.statusState()))
                .thenComparingInt(p -> typeOrder(p.type()))
                .thenComparing((PointItem p) -> p.analog() && p.value() != null ? p.value() : Double.NEGATIVE_INFINITY,
                        Comparator.reverseOrder())
                .thenComparing(p -> p.address() == null ? "" : p.address())
                .thenComparing(PointItem::code));

        // 构造分站列表（融合 STATION_INFO 与测点归属分站，确保托管库等分站表缺失时也能完整呈现）
        Map<String, Station> stationMeta = new LinkedHashMap<>();
        for (Station st : mf.stationRows()) {
            if (st.code() != null) stationMeta.putIfAbsent(st.code(), st);
        }
        List<StationItem> stations = new ArrayList<>();
        for (Station st : stationMeta.values()) {
            int[] cnt = stationStats.getOrDefault(st.code(), new int[3]);
            stations.add(buildStationItem(st.code(), st.address(), st.status(), st.powerStatus(), st.valueTime(), cnt, mf.offline()));
        }
        for (Map.Entry<String, int[]> e : stationStats.entrySet()) {
            if ("UNKNOWN".equals(e.getKey()) || stationMeta.containsKey(e.getKey())) continue;
            stations.add(buildStationItem(e.getKey(), "分站 " + shortStationCode(e.getKey()), "9", "9", null, e.getValue(), mf.offline()));
        }
        stations.sort(Comparator.comparingInt((StationItem s) -> stationRank(s.state())).thenComparing(StationItem::code));

        int stationsAbnormal = (int) stations.stream().filter(s -> !"ok".equals(s.state())).count();

        // 类型树分组
        List<TypeGroup> typeGroups = new ArrayList<>();
        for (Map.Entry<String, int[]> e : typeStats.entrySet()) {
            String t = e.getKey();
            int[] cnt = e.getValue();
            typeGroups.add(new TypeGroup(t, typeNames.getOrDefault(t, t), typeAnalog.getOrDefault(t, false),
                    cnt[0], cnt[1], cnt[2], cnt[3]));
        }
        typeGroups.sort(Comparator.comparingInt((TypeGroup g) -> typeOrder(g.type()))
                .thenComparing(Comparator.comparingInt(TypeGroup::total).reversed()));

        // 进行中与近期已结束报警（带矿上填报原因/处置）
        List<MineAlarmItem> ongoing = mf.ongoing() == null ? List.of()
                : mf.ongoing().stream().map(la -> toLiveItem(la, now)).toList();
        int ongoingAlarms = (int) ongoing.stream().filter(a -> "ALARM".equals(a.level())).count();
        int ongoingFaults = (int) ongoing.stream().filter(a -> "FAULT".equals(a.level())).count();

        List<MineAlarmItem> recentEnded = new ArrayList<>();
        if (mf.events() != null) {
            for (AlarmEvent e : mf.events()) {
                if (!e.ended() || e.level() == Codes.Level.INFO) continue;
                recentEnded.add(toEventItem(e, now));
                if (recentEnded.size() >= 60) break;
            }
        }

        MineSummary summary = new MineSummary(
                mf.code(), mf.name(), mf.fullName(), mf.region(), snap.db(),
                mf.offline(), mf.realtimeLoaded(), mf.alarmsLoaded(),
                fmt(now), fmt(mf.lastSeen()), fmt(mf.lastUpload()),
                mf.sensors(), mf.sensorsOnline(), stations.size(), stationsAbnormal,
                ongoingAlarms, ongoingFaults, mf.ch4At(), mf.coAt(),
                mf.ch4Trend(), mf.coTrend(), mf.ch4TrendPeaks(), mf.coTrendPeaks(), mf.kinds());

        return new MinePointsView(summary, stations, typeGroups, points, ongoing, recentEnded);
    }

    private static StationItem buildStationItem(String code, String address, String comm, String power,
            LocalDateTime valueTime, int[] cnt, boolean mineOffline) {
        String commCode = comm == null ? "9" : comm.trim();
        String powerCode = power == null ? "9" : power.trim();
        String commName = switch (commCode) {
            case "0" -> "通讯正常";
            case "1" -> "通讯中断";
            case "2" -> "分站故障";
            default -> "通讯未知";
        };
        String powerName = switch (powerCode) {
            case "1" -> "交流供电";
            case "2" -> "直流备电";
            case "0" -> "电源故障";
            default -> "电源未知";
        };
        String state;
        if (mineOffline || "1".equals(commCode) || "2".equals(commCode) || "0".equals(powerCode)) {
            state = "down";
        } else if ("2".equals(powerCode) || cnt[2] > 0) {
            state = "warn";
        } else {
            state = "ok";
        }
        String addr = (address == null || address.isBlank()) ? "分站 " + shortStationCode(code) : address;
        return new StationItem(code, addr, commCode, commName, powerCode, powerName, state, cnt[0], cnt[1], cnt[2], fmt(valueTime));
    }

    private static MineAlarmItem toLiveItem(LiveAlarm la, LocalDateTime now) {
        AlarmEvent e = la.event();
        long sec = Math.max(0, Duration.between(e.start(), now).getSeconds());
        Double val = la.readingLost() ? e.maxValue() : (la.value() != null ? la.value() : e.maxValue());
        return new MineAlarmItem(e.key(), e.sensor(), e.sensorType(), SensorTypes.name(e.sensorType(), e.gas()),
                e.address(), e.type(), SensorTypes.eventTypeName(e), e.level().name(),
                fmt(e.start()), null, false, sec, val, e.alarmValue(), SensorTypes.unit(e.unit(), e.sensorType(), e.gas()),
                e.low(), e.source(), e.unreported(), e.repeat(), e.estimated(), la.readingLost(),
                fmt(la.recoveredSince()), e.closeReason(), la.companions(), toReport(e.report()));
    }

    private static MineAlarmItem toEventItem(AlarmEvent e, LocalDateTime now) {
        Long sec = e.end() == null ? null : Math.max(0, Duration.between(e.start(), e.end()).getSeconds());
        return new MineAlarmItem(e.key(), e.sensor(), e.sensorType(), SensorTypes.name(e.sensorType(), e.gas()),
                e.address(), e.type(), SensorTypes.eventTypeName(e), e.level().name(),
                fmt(e.start()), fmt(e.end()), e.ended(), sec, e.maxValue(), e.alarmValue(),
                SensorTypes.unit(e.unit(), e.sensorType(), e.gas()),
                e.low(), e.source(), e.unreported(), e.repeat(), e.estimated(), false, null, e.closeReason(),
                List.of(), toReport(e.report()));
    }

    static MineReportView toReport(AlarmEvent.MineReport r) {
        if (r == null || !r.present()) return null;
        return new MineReportView(r.reason(), r.handle(), fmt(r.addTime()), r.addPeople());
    }

    private static boolean isOnline(Sensor s, LocalDateTime now, SensorRules rules) {
        if (s.valueTime() == null) return false;
        if ((s.status() & Codes.ST_NOT_REAL) != 0) return false;
        return !s.valueTime().isBefore(now.minusMinutes(rules.onlineWindowMinutes()));
    }

    private static String faultBitName(int bits) {
        if ((bits & Codes.ST_SENSOR_FAULT) != 0) return "传感器故障";
        if ((bits & Codes.ST_STATION_FAULT) != 0) return "分站故障";
        if ((bits & Codes.ST_OVER_RANGE) != 0) return "超量程";
        if ((bits & Codes.ST_NO_PATROL) != 0) return "不巡检";
        if ((bits & Codes.ST_PAUSED) != 0) return "暂停";
        return "设备故障";
    }

    private static int stateRank(String st) {
        return switch (st) {
            case "alarm" -> 0;
            case "fault" -> 1;
            case "offline" -> 2;
            case "calibrate" -> 3;
            default -> 4;
        };
    }

    private static int stationRank(String st) {
        return switch (st) {
            case "down" -> 0;
            case "warn" -> 1;
            default -> 2;
        };
    }

    private static int typeOrder(String type) {
        int idx = type == null ? -1 : TYPE_ORDER.indexOf(type);
        return idx >= 0 ? idx : 100;
    }

    private static String shortStationCode(String code) {
        if (code == null) return "";
        return code.length() > 5 ? code.substring(code.length() - 5) : code;
    }

    private static String fmt(LocalDateTime t) {
        return t == null ? null : DbTime.fmt(t);
    }
}

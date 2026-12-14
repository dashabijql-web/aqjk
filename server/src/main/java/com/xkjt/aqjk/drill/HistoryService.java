package com.xkjt.aqjk.drill;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.drill.HistorySampler.RawPoint;
import com.xkjt.aqjk.drill.HistorySampler.SampledRaw;
import com.xkjt.aqjk.drill.HistorySampler.StatPoint;
import com.xkjt.aqjk.drill.MinePointsService.MineReportView;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.AlarmEvent;
import com.xkjt.aqjk.screen.Codes;
import com.xkjt.aqjk.screen.DbSnapshot;
import com.xkjt.aqjk.screen.MineFacts;
import com.xkjt.aqjk.screen.Rows;
import com.xkjt.aqjk.screen.Rows.Sensor;
import com.xkjt.aqjk.screen.ScreenCache;
import com.xkjt.aqjk.screen.SensorKind;
import com.xkjt.aqjk.screen.SensorRules;
import com.xkjt.aqjk.screen.SensorTypes;

/**
 * B 测点历史曲线后端服务（{@code GET /api/history}）：
 * <ul>
 * <li>≤ 24 小时（或开关量）查原始日表 {@code SENSOR_MONITOR_yyyyMMdd}，执行 Min-Max 分桶抽稀或开关量跳变压缩；</li>
 * <li>> 24 小时且 ≤ 30 天（模拟量）查 5 分钟统计表 {@code SENSOR_STATISTIC_yyyyMM}，返回 max/avg/min 包络与玉华偏移修正；</li>
 * <li>叠加该测点在该时段内的历史报警 / 标校 / 故障背景带（含矿上填报原因与处置，并融合 SQLite 平台判出报警）。</li>
 * </ul>
 */
@Service
public class HistoryService {

    public static final Duration MAX_RANGE = Duration.ofDays(30);
    public static final Duration RAW_THRESHOLD = Duration.ofHours(24);
    /** 郭家河 / 新安 / 张双楼 5 分钟统计已知存在重复/缺失，前端展示温和提示。 */
    private static final java.util.Set<String> STAT_UNRELIABLE_MINES = java.util.Set.of(
            "610301006605", "620823009201", "620823009203");

    private final ScreenCache cache;
    private final DrillOraclePort port;
    private final Map<String, Mine> mineMeta;

    public HistoryService(ScreenCache cache, DrillOraclePort port, AqjkProperties props) {
        this.cache = cache;
        this.port = port;
        Map<String, Mine> m = new HashMap<>();
        if (props.mines() != null) props.mines().forEach(x -> m.put(x.code(), x));
        this.mineMeta = m;
    }

    public record SensorMeta(String code, String mine, String mineName, String region, String station,
            String type, String typeName, boolean analog, String address, String unit,
            Double alarmMax, Double alarmMin, Double disAlarmMax, Double cutoffMax, Double recoverMax,
            Double currentValue, String currentOther, String currentStateText, String currentTime, int currentStatus) {}

    public record SeriesPoint(String t, Double v, Double max, Double avg, Double min, String raw, int status,
            boolean gapAfter, boolean shifted, String origSlot) {}

    public record Band(String key, String kind, String type, String typeName, String start, String end, boolean ended,
            Long durationSeconds, Double peakValue, Double alarmValue, String unit, boolean low, String source,
            boolean unreported, MineReportView report) {}

    public record HistorySummary(Double maxValue, String maxTime, Double minValue, String minTime, Double avgValue,
            int rawCount, int returnedCount, boolean downsampled, boolean statShifted, boolean statUnreliable) {}

    public record HistoryView(SensorMeta sensor, String mode, String from, String to,
            List<SeriesPoint> points, List<Band> bands, HistorySummary summary) {}

    /**
     * 先按内存实时表查测点真实归属矿；找不到（已删历史测点）时退回测点编码前 12 位，绝不信任前端传入的 mineCode。
     */
    public Optional<String> resolveSensorMine(String sensorCode) {
        if (sensorCode == null || sensorCode.isBlank()) return Optional.empty();
        Optional<String> cached = cache.mineOfSensor(sensorCode);
        if (cached.isPresent()) return cached;
        if (sensorCode.length() >= 12) {
            String prefix = sensorCode.substring(0, 12);
            if (mineMeta.containsKey(prefix)) return Optional.of(prefix);
        }
        return Optional.empty();
    }

    /**
     * 查询单测点历史曲线、阈值、背景带与汇总统计。
     */
    public HistoryView query(AuthorizedMines scope, String mineCode, String sensorCode, LocalDateTime from, LocalDateTime to) {
        if (from == null || to == null || !to.isAfter(from)) {
            throw new IllegalArgumentException("时间范围无效：结束时间必须晚于开始时间");
        }
        Duration span = Duration.between(from, to);
        if (span.compareTo(MAX_RANGE) > 0) {
            throw new IllegalArgumentException("单次查询跨度不能超过 30 天");
        }
        Mine mine = mineMeta.get(mineCode);
        if (mine == null || !scope.contains(mineCode)) {
            throw new IllegalArgumentException("未找到该矿或无权访问：" + mineCode);
        }

        // 查找实时表缓存中的测点元数据（含阈值与最新值）；已删历史测点回退取历史报警表中的安装位置
        Sensor cachedSensor = findSensor(scope, mineCode, sensorCode);
        SensorRules rules = cache.rules();
        List<Rows.Alarm> rawAlarmRows = port.loadSensorAlarms(mine.db(), sensorCode, from, to);
        String alarmAddress = rawAlarmRows.stream()
                .map(Rows.Alarm::address)
                .filter(a -> a != null && !a.isBlank())
                .findFirst()
                .orElse(null);
        String sType = cachedSensor != null ? cachedSensor.type() : Codes.typeFromCode(sensorCode);
        String address = cachedSensor != null && cachedSensor.address() != null && !cachedSensor.address().isBlank()
                ? cachedSensor.address()
                : (alarmAddress != null ? alarmAddress : sensorCode);
        SensorKind gas = rules.envGas(mineCode, sType, address);
        String typeName = SensorTypes.name(sType, gas);
        boolean analog = cachedSensor != null
                ? ("MN".equals(cachedSensor.valueType()) || SensorTypes.analog(cachedSensor.type()))
                : SensorTypes.analog(sType);
        String unit = SensorTypes.unit(cachedSensor == null ? null : cachedSensor.unit(), sType, gas);

        SensorMeta meta = new SensorMeta(
                sensorCode, mineCode, mine.name(), mine.region(),
                cachedSensor == null ? null : cachedSensor.station(),
                sType, typeName, analog, address, unit,
                cachedSensor == null ? null : cachedSensor.alarmMax(),
                cachedSensor == null ? null : cachedSensor.alarmMin(),
                cachedSensor == null ? null : cachedSensor.disAlarmMax(),
                cachedSensor == null ? null : cachedSensor.cutoffMax(),
                cachedSensor == null ? null : cachedSensor.recoverMax(),
                cachedSensor == null ? null : cachedSensor.value(),
                cachedSensor == null ? null : cachedSensor.other(),
                cachedSensor == null || analog ? null : SensorTypes.stateText(sType, cachedSensor.other()),
                cachedSensor == null || cachedSensor.valueTime() == null ? null : DbTime.fmt(cachedSensor.valueTime()),
                cachedSensor == null ? 0 : cachedSensor.status());

        boolean useRaw = !analog || span.compareTo(RAW_THRESHOLD) <= 0;
        String mode = !analog ? "switch" : (useRaw ? "raw" : "stat5m");

        List<SeriesPoint> series;
        int rawCount;
        boolean downsampled;
        boolean anyShifted = false;
        Double maxVal = null, minVal = null;
        String maxTime = null, minTime = null;
        double sum = 0;
        int valCnt = 0;

        if (useRaw) {
            List<RawPoint> loaded = port.loadRawReadings(mine.db(), mineCode, sensorCode, from, to);
            List<RawPoint> sorted = new ArrayList<>(loaded);
            sorted.sort(Comparator.comparing(RawPoint::time));
            SampledRaw sampled = analog ? HistorySampler.sampleAnalogRaw(sorted) : HistorySampler.compressSwitchRaw(sorted);
            rawCount = sampled.rawCount();
            downsampled = sampled.downsampled();
            series = new ArrayList<>(sampled.points().size());
            for (RawPoint p : sampled.points()) {
                String ts = DbTime.fmt(p.time());
                series.add(new SeriesPoint(ts, p.value(), null, null, null, p.rawValue(), p.status(), p.gapAfter(), false, null));
            }
            // 极值与均值按原始有效读数算，保证不因抽稀偏移
            for (RawPoint p : sorted) {
                if ((p.status() & Codes.ST_NOT_REAL) != 0 || p.value() == null) continue;
                double v = p.value();
                if (maxVal == null || v > maxVal) { maxVal = v; maxTime = DbTime.fmt(p.time()); }
                if (minVal == null || v < minVal) { minVal = v; minTime = DbTime.fmt(p.time()); }
                sum += v;
                valCnt++;
            }
        } else {
            List<StatPoint> loaded = port.loadStatReadings(mine.db(), mineCode, sensorCode, from, to);
            List<StatPoint> norm = HistorySampler.normalizeStats(mineCode, loaded).stream()
                    .filter(sp -> !sp.time().isBefore(from) && sp.time().isBefore(to))
                    .toList();
            rawCount = loaded.size();
            downsampled = false;
            series = new ArrayList<>(norm.size());
            for (StatPoint sp : norm) {
                if (sp.shifted()) anyShifted = true;
                String ts = DbTime.fmt(sp.time());
                series.add(new SeriesPoint(ts, sp.max(), sp.max(), sp.avg(), sp.min(), null, 0, sp.gapAfter(),
                        sp.shifted(), sp.originalSlotStart() == null ? null : DbTime.fmt(sp.originalSlotStart())));
                if (sp.max() != null && (maxVal == null || sp.max() > maxVal)) {
                    maxVal = sp.max();
                    maxTime = DbTime.fmt(sp.maxTime() != null ? sp.maxTime() : sp.time());
                }
                if (sp.min() != null && (minVal == null || sp.min() < minVal)) {
                    minVal = sp.min();
                    minTime = DbTime.fmt(sp.minTime() != null ? sp.minTime() : sp.time());
                }
                if (sp.avg() != null) {
                    sum += sp.avg();
                    valCnt++;
                }
            }
        }

        // 查询历史报警与背景带（矿上 Oracle + 本机 SQLite 平台判出）
        List<Band> bands = buildBands(scope, rawAlarmRows, sensorCode, cachedSensor, rules, from, to);
        Double avgVal = valCnt > 0 ? Math.round((sum / valCnt) * 1000.0) / 1000.0 : null;
        HistorySummary summary = new HistorySummary(maxVal, maxTime, minVal, minTime, avgVal,
                rawCount, series.size(), downsampled, anyShifted, !useRaw && STAT_UNRELIABLE_MINES.contains(mineCode));

        return new HistoryView(meta, mode, DbTime.fmt(from), DbTime.fmt(to), series, bands, summary);
    }

    private List<Band> buildBands(AuthorizedMines scope, List<Rows.Alarm> rawRows, String sensorCode, Sensor cachedSensor,
            SensorRules rules, LocalDateTime from, LocalDateTime to) {
        // 按 (sensor, type, start) 去重，保留最完整行（与 AlarmBook 一致）
        Map<String, List<Rows.Alarm>> grouped = new HashMap<>();
        for (Rows.Alarm a : rawRows) {
            String key = a.sensor() + "|" + a.type() + "|" + DbTime.fmt(a.start());
            grouped.computeIfAbsent(key, k -> new ArrayList<>(1)).add(a);
        }
        List<Band> bands = new ArrayList<>();
        String sType = cachedSensor != null ? cachedSensor.type() : Codes.typeFromCode(sensorCode);
        String mineCode = cachedSensor != null ? cachedSensor.mine() : sensorCode.substring(0, Math.min(12, sensorCode.length()));
        SensorKind gas = rules.envGas(mineCode, sType, cachedSensor == null ? null : cachedSensor.address());

        for (Map.Entry<String, List<Rows.Alarm>> e : grouped.entrySet()) {
            List<Rows.Alarm> same = e.getValue();
            Rows.Alarm best = same.stream().max(Comparator.comparing(Rows.Alarm::ended)
                    .thenComparing(Rows.Alarm::end, Comparator.nullsFirst(Comparator.naturalOrder()))
                    .thenComparing(Rows.Alarm::id)).orElseThrow();
            String reason = best.reason(), handle = best.handle(), addPeople = best.addPeople();
            LocalDateTime addTime = best.addTime();
            Double max = best.maxValue();
            for (Rows.Alarm a : same) {
                if (reason == null && a.reason() != null) reason = a.reason();
                if (handle == null && a.handle() != null) handle = a.handle();
                if (addTime == null && a.addTime() != null) addTime = a.addTime();
                if (addPeople == null && a.addPeople() != null) addPeople = a.addPeople();
                if (a.maxValue() != null && (max == null || a.maxValue() > max)) max = a.maxValue();
            }
            Codes.Level lv = Codes.level(best.type(), sType);
            String kind = switch (lv) {
                case ALARM -> "alarm";
                case INFO -> "calibrate";
                case FAULT -> "fault";
                case WARN -> "warn";
                default -> "other";
            };
            // 未闭合老孤儿若早于窗口且无结束时间，不画成贯穿整张图的红条
            if (!best.ended() && best.start().isBefore(from.minusHours(24))) continue;
            Long dur = best.end() == null ? null : Math.max(0, Duration.between(best.start(), best.end()).getSeconds());
            MineReportView rep = (reason != null || handle != null)
                    ? new MineReportView(reason, handle, addTime == null ? null : DbTime.fmt(addTime), addPeople) : null;
            bands.add(new Band(e.getKey(), kind, best.type(), bandTypeName(best.type(), sType),
                    DbTime.fmt(best.start()), best.end() == null ? null : DbTime.fmt(best.end()), best.ended(), dur,
                    max, cachedSensor == null ? null : cachedSensor.alarmMax(),
                    SensorTypes.unit(best.unit(), sType, gas), false, AlarmEvent.MINE, false, rep));
        }

        // 并入 SQLite 平台判出、未对上矿上记录的报警
        for (AlarmEvent de : cache.loadDerivedEventsForSensor(scope, sensorCode, from, to)) {
            Long dur = de.end() == null ? null : Math.max(0, Duration.between(de.start(), de.end()).getSeconds());
            bands.add(new Band(de.key(), "alarm", de.type(), bandTypeName(de.type(), de.sensorType()),
                    DbTime.fmt(de.start()), de.end() == null ? null : DbTime.fmt(de.end()), de.ended(), dur,
                    de.maxValue(), de.alarmValue(), SensorTypes.unit(de.unit(), de.sensorType(), de.gas()),
                    de.low(), de.source(), de.unreported(), null));
        }

        bands.sort(Comparator.comparing(Band::start).reversed());
        return bands;
    }

    /** 开关量的 001 报警优先显示真实状态语义（如风筒“无风”、局扇“停”、风门“开”），不再笼统写成“超限”。 */
    private static String bandTypeName(String alarmType, String sensorType) {
        return SensorTypes.eventTypeName(alarmType, sensorType);
    }

    private Sensor findSensor(AuthorizedMines scope, String mineCode, String sensorCode) {
        for (DbSnapshot snap : cache.snapshots(scope)) {
            MineFacts mf = snap.mines().get(mineCode);
            if (mf == null) continue;
            for (Sensor s : mf.pointRows()) {
                if (sensorCode.equals(s.code())) return s;
            }
        }
        return null;
    }
}

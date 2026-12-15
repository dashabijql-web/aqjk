package com.xkjt.aqjk.drill;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.auth.scope.MineAccessDeniedException;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.auth.scope.RequireMineScope;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.drill.AlarmCenterService.AlarmCenterView;
import com.xkjt.aqjk.drill.FanDualStopService.FanDualStopView;
import com.xkjt.aqjk.drill.HistoryService.HistoryView;
import com.xkjt.aqjk.drill.MinePointsService.MinePointsView;
import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.oracle.DbTime;

/**
 * 下钻查询控制器（第三阶段 D 单矿页 / B 测点历史 / C 报警中心）。
 * 全部接口均加 {@link RequireMineScope} 并通过 {@link MineAccessGuard} 签发通行证。
 */
@RestController
public class DrillController {

    private final MineAccessGuard guard;
    private final MinePointsService minePoints;
    private final HistoryService history;
    private final AlarmCenterService alarmCenter;
    private final FanDualStopService fanDualStop;
    private final AqjkProperties props;

    public DrillController(MineAccessGuard guard, MinePointsService minePoints, HistoryService history,
            AlarmCenterService alarmCenter, FanDualStopService fanDualStop, AqjkProperties props) {
        this.guard = guard;
        this.minePoints = minePoints;
        this.history = history;
        this.alarmCenter = alarmCenter;
        this.fanDualStop = fanDualStop;
        this.props = props;
    }

    /** D 单矿页：返回该矿概览、分站矩阵、传感器类型树、测点明细与进行中/近期报警（纯内存缓存，零 Oracle 查库）。 */
    @RequireMineScope
    @GetMapping("/api/mines/{code}/points")
    public ResponseEntity<?> minePoints(@AuthenticationPrincipal AqjkUser user, @PathVariable("code") String code) {
        AuthorizedMines scope = guard.require(user, code);
        return minePoints.getMinePoints(scope, code)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("code", "MINE_NOT_FOUND", "message", "未找到该矿井缓存数据")));
    }

    /**
     * B 测点历史：按测点真实归属矿鉴权（绝不信前端传矿），24 小时内查原始日表并 Min-Max 抽稀，>24 小时查 5 分钟统计。
     */
    @RequireMineScope
    @GetMapping("/api/history")
    public HistoryView sensorHistory(@AuthenticationPrincipal AqjkUser user,
            @RequestParam("sensor") String sensor,
            @RequestParam(value = "from", required = false) String fromStr,
            @RequestParam(value = "to", required = false) String toStr) {
        String realMine = history.resolveSensorMine(sensor)
                .orElseThrow(() -> new MineAccessDeniedException("未知测点或无权访问：" + sensor));
        AuthorizedMines scope = guard.require(user, realMine);
        LocalDateTime to = parseOrDefault(toStr, LocalDateTime.now(DbTime.ZONE).withNano(0));
        LocalDateTime from = parseOrDefault(fromStr, to.minusHours(24));
        return history.query(scope, realMine, sensor, from, to);
    }

    /**
     * C 报警中心：支持按片区/矿、级别/类型、传感器类型、时间（最长 90 天）、状态、关键词筛选，并同步返回 2×2 统计分析。
     */
    @RequireMineScope
    @GetMapping("/api/alarms")
    public AlarmCenterView alarms(@AuthenticationPrincipal AqjkUser user,
            @RequestParam(value = "from", required = false) String fromStr,
            @RequestParam(value = "to", required = false) String toStr,
            @RequestParam(value = "mine", required = false) String mine,
            @RequestParam(value = "region", required = false) String region,
            @RequestParam(value = "level", defaultValue = "alarm") String level,
            @RequestParam(value = "alarmType", required = false) String alarmType,
            @RequestParam(value = "sensorType", required = false) String sensorType,
            @RequestParam(value = "status", defaultValue = "all") String status,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "raw", defaultValue = "false") boolean raw,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "50") int pageSize) {
        List<String> requested = resolveRequestedMines(mine, region);
        AuthorizedMines scope = guard.resolve(user, requested);
        LocalDateTime to = parseOrDefault(toStr, LocalDateTime.now(DbTime.ZONE).withNano(0));
        LocalDateTime from = parseOrDefault(fromStr, to.minusHours(24));
        return alarmCenter.query(scope, new AlarmCenterService.Query(
                from, to, level, alarmType, sensorType, status, keyword, raw, page, pageSize));
    }

    /**
     * 局扇 / 主扇主备同停监控专区：返回全集团（按账号矿权裁剪）主备风机实时状态、同停历史记录及近 24h 已过滤的单机切换记录。
     */
    @RequireMineScope
    @GetMapping("/api/fans/dual-stop")
    public FanDualStopView fanDualStop(@AuthenticationPrincipal AqjkUser user,
            @RequestParam(value = "mine", required = false) String mine,
            @RequestParam(value = "region", required = false) String region,
            @RequestParam(value = "kind", defaultValue = "all") String kind,
            @RequestParam(value = "days", defaultValue = "7") int days) {
        List<String> requested = resolveRequestedMines(mine, region);
        AuthorizedMines scope = guard.resolve(user, requested);
        return fanDualStop.query(scope, kind, days);
    }

    private List<String> resolveRequestedMines(String mine, String region) {
        if (mine != null && !mine.isBlank()) return List.of(mine.trim());
        if (region != null && !region.isBlank() && props.mines() != null) {
            String reg = region.trim();
            List<String> byRegion = props.mines().stream()
                    .filter(m -> reg.equalsIgnoreCase(m.region()))
                    .map(Mine::code)
                    .toList();
            if (byRegion.isEmpty()) throw new IllegalArgumentException("未知片区：" + reg);
            return byRegion;
        }
        return null;
    }

    private static LocalDateTime parseOrDefault(String s, LocalDateTime fallback) {
        if (s == null || s.isBlank()) return fallback;
        String normalized = s.trim().replace('T', ' ');
        if (normalized.length() == 16) normalized += ":00";
        LocalDateTime parsed = DbTime.parse(normalized);
        if (parsed == null) throw new IllegalArgumentException("时间格式不对，应为 yyyy-MM-dd HH:mm:ss：" + s);
        return parsed;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("code", "BAD_REQUEST", "message", e.getMessage()));
    }

    @ExceptionHandler(DbException.class)
    public ResponseEntity<Map<String, String>> dbError(DbException e) {
        HttpStatus status = switch (e.kind()) {
            case BUSY -> HttpStatus.TOO_MANY_REQUESTS;
            case TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
            default -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return ResponseEntity.status(status).body(Map.of("code", "DB_" + e.kind().name(), "message", e.getMessage()));
    }
}

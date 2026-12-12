package com.xkjt.aqjk.web;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.auth.scope.RequireMineScope;
import com.xkjt.aqjk.oracle.DbException;
import com.xkjt.aqjk.screen.AlarmCenter;
import com.xkjt.aqjk.screen.HistoryView;
import com.xkjt.aqjk.screen.PointHistory;

@RestController
public class HistoryController {
    private final MineAccessGuard guard;
    private final PointHistory history;

    private final AlarmCenter alarms;

    public HistoryController(MineAccessGuard guard, PointHistory history, AlarmCenter alarms) {
        this.alarms = alarms;
        this.guard = guard;
        this.history = history;
    }

    @RequireMineScope
    @GetMapping("/api/mine/history")
    public HistoryView history(@AuthenticationPrincipal AqjkUser user, @RequestParam String mineCode,
            @RequestParam String sensorCode, @RequestParam String from, @RequestParam String to) {
        return history.query(guard.require(user, mineCode), sensorCode, from, to);
    }

    @RequireMineScope
    @GetMapping("/api/alarms")
    public AlarmCenter.View alarms(@AuthenticationPrincipal AqjkUser user, @RequestParam(required = false) List<String> mineCode,
            @RequestParam String from, @RequestParam String to, @RequestParam(defaultValue = "false") boolean raw) {
        return alarms.query(guard.resolve(user, mineCode), from, to, raw);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> invalid() {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_RANGE", "message", "请检查查询参数和时间范围"));
    }

    @ExceptionHandler(DbException.class)
    public ResponseEntity<Map<String, String>> failed(DbException e) {
        return ResponseEntity.status(503).body(Map.of("code", e.kind().name(), "message", switch (e.kind()) {
            case BUSY -> "历史查询繁忙，请稍后重试";
            case TIMEOUT -> "历史查询超时，请缩短时段重试";
            case MISSING_TABLE -> "所选时段缺少历史分表";
            default -> "暂时无法读取历史数据";
        }));
    }
}

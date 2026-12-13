package com.xkjt.aqjk.anomaly;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.xkjt.aqjk.anomaly.AnomalyService.AnomalyListView;
import com.xkjt.aqjk.anomaly.AnomalyService.MutationListView;
import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.auth.scope.RequireMineScope;

/**
 * F 异常发现与 F0 突变试算控制器（全部 {@link RequireMineScope} 鉴权）。
 */
@RestController
public class AnomalyController {

    private final MineAccessGuard guard;
    private final AnomalyService service;

    public AnomalyController(MineAccessGuard guard, AnomalyService service) {
        this.guard = guard;
        this.service = service;
    }

    @RequireMineScope
    @GetMapping("/api/anomalies")
    public AnomalyListView listAll(@AuthenticationPrincipal AqjkUser user,
            @RequestParam(value = "mine", required = false) String mine,
            @RequestParam(value = "rule", required = false) String rule,
            @RequestParam(value = "severity", required = false) String severity,
            @RequestParam(value = "limit", defaultValue = "100") int limit) {
        AuthorizedMines scope = (mine != null && !mine.isBlank())
                ? guard.require(user, mine.trim())
                : guard.resolve(user, null);
        return service.listAnomalies(scope, rule, severity, limit);
    }

    @RequireMineScope
    @GetMapping("/api/mines/{code}/anomalies")
    public AnomalyListView listByMine(@AuthenticationPrincipal AqjkUser user,
            @PathVariable("code") String code,
            @RequestParam(value = "rule", required = false) String rule,
            @RequestParam(value = "limit", defaultValue = "50") int limit) {
        AuthorizedMines scope = guard.require(user, code);
        return service.listAnomalies(scope, rule, null, limit);
    }

    @RequireMineScope
    @GetMapping("/api/mines/{code}/mutations")
    public MutationListView listMineMutations(@AuthenticationPrincipal AqjkUser user,
            @PathVariable("code") String code,
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "limit", defaultValue = "50") int limit) {
        AuthorizedMines scope = guard.require(user, code);
        return service.listMineMutations(scope, code, type, limit);
    }
}

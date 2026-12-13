package com.xkjt.aqjk.brief;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.auth.scope.RequireMineScope;
import com.xkjt.aqjk.brief.BriefModels.BriefListView;

/**
 * E 每日安全简报控制器（全部 {@link RequireMineScope}，受限账号自动裁剪至授权矿范围）。
 */
@RestController
public class BriefController {

    private final MineAccessGuard guard;
    private final BriefService service;

    public BriefController(MineAccessGuard guard, BriefService service) {
        this.guard = guard;
        this.service = service;
    }

    @RequireMineScope
    @GetMapping("/api/briefs")
    public BriefListView list(@AuthenticationPrincipal AqjkUser user,
            @RequestParam(value = "limit", defaultValue = "30") int limit) {
        AuthorizedMines scope = guard.resolve(user, null);
        return service.listBriefs(scope, user.allMines(), limit);
    }

    @RequireMineScope
    @GetMapping("/api/briefs/{date}")
    public ResponseEntity<?> byDate(@AuthenticationPrincipal AqjkUser user, @PathVariable("date") String date) {
        AuthorizedMines scope = guard.resolve(user, null);
        if (!date.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return ResponseEntity.badRequest().body(Map.of("code", "BAD_REQUEST", "message", "日期格式应为 yyyy-MM-dd"));
        }
        return service.getBrief(scope, user.allMines(), date)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("code", "BRIEF_NOT_FOUND", "message", "暂无 " + date + " 的安全简报")));
    }
}

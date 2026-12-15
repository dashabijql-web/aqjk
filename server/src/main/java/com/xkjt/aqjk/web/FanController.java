package com.xkjt.aqjk.web;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.auth.scope.RequireMineScope;
import com.xkjt.aqjk.screen.FanMonitorView;

@RestController
public class FanController {
    private final MineAccessGuard guard;
    private final FanMonitorView view;
    public FanController(MineAccessGuard guard, FanMonitorView view) { this.guard = guard; this.view = view; }

    @RequireMineScope
    @GetMapping("/api/fans/dual-stop")
    public FanMonitorView.Response dualStop(@AuthenticationPrincipal AqjkUser user,
            @RequestParam(required = false) String mine, @RequestParam(required = false) String region,
            @RequestParam(defaultValue = "all") String kind, @RequestParam(defaultValue = "7") int days) {
        return view.query(guard.resolve(user, null), mine, region, kind, days);
    }
}

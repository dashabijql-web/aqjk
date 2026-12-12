package com.xkjt.aqjk.web;

import java.time.Instant;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.auth.scope.RequireMineScope;
import com.xkjt.aqjk.screen.BriefService;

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
    public BriefService.View briefs(@AuthenticationPrincipal AqjkUser user, @RequestParam(required = false) String date) {
        return service.read(guard.resolve(user, null), date, Instant.now());
    }
}

package com.xkjt.aqjk.web;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.auth.scope.RequireMineScope;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.ReviewStore;
import com.xkjt.aqjk.screen.GasTrial;

@RestController
public class ReviewController {
    private final MineAccessGuard guard;
    private final ReviewStore store;
    private final GasTrial trial;
    public ReviewController(MineAccessGuard guard, ReviewStore store, GasTrial trial) {
        this.guard = guard;
        this.store = store;
        this.trial = trial;
    }

    @RequireMineScope
    @GetMapping("/api/mine/gas-trial")
    public GasTrial.View trial(@AuthenticationPrincipal AqjkUser user, @RequestParam String mineCode) {
        return trial.read(guard.require(user,mineCode));
    }

    @RequireMineScope
    @GetMapping("/api/reviews")
    public List<ReviewStore.Entry> reviews(@AuthenticationPrincipal AqjkUser user, @RequestParam(required = false) String mineCode) {
        var scope = mineCode == null ? guard.resolve(user, null) : guard.require(user, mineCode);
        return store.recent(scope, LocalDateTime.now(DbTime.ZONE).plusSeconds(1));
    }
}

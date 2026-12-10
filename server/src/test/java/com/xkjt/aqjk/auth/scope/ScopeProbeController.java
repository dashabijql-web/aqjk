package com.xkjt.aqjk.auth.scope;

import java.util.List;
import java.util.Map;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.xkjt.aqjk.auth.AqjkUser;

/** 只在测试里有：模拟一个按矿取数的业务接口，测跨矿越权（以后 /api/screen、单矿页照这个写）。 */
@RestController
public class ScopeProbeController {

    private final MineAccessGuard guard;

    public ScopeProbeController(MineAccessGuard guard) {
        this.guard = guard;
    }

    @RequireMineScope
    @GetMapping("/api/test/mines")
    public Map<String, Object> mines(@AuthenticationPrincipal AqjkUser user, @RequestParam(required = false) List<String> mine) {
        AuthorizedMines am = guard.resolve(user, mine);
        return Map.of("codes", am.codes(), "byDb", am.byDb());
    }
}

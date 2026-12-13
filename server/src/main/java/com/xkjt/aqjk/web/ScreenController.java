package com.xkjt.aqjk.web;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.auth.scope.RequireMineScope;
import com.xkjt.aqjk.screen.MinePoints;
import com.xkjt.aqjk.screen.ScreenProjector;
import com.xkjt.aqjk.screen.ScreenView;

/**
 * 首页数据（A4）。页面每 10 秒取一次；只读内存快照，不查库。
 * 路径就是 {@code GET /api/screen}，和 SessionGuardFilter.POLLING 一致（轮询不算"在用"，不能加尾斜杠、不能改名）。
 * 首页不收参数：账号能看的矿全给（以后按片区看的参数要先展开成矿编码再交给 MineAccessGuard，第十轮第 5 题第 4 条）。
 */
@RestController
public class ScreenController {

    private final MineAccessGuard guard;
    private final ScreenProjector projector;

    public ScreenController(MineAccessGuard guard, ScreenProjector projector) {
        this.guard = guard;
        this.projector = projector;
    }

    @RequireMineScope
    @GetMapping("/api/mine/points")
    public MinePoints points(@AuthenticationPrincipal AqjkUser user, @RequestParam String mineCode,
            @RequestParam(required = false) List<String> eventSensor) {
        return projector.points(guard.require(user, mineCode), eventSensor == null ? List.of() : eventSensor);
    }

    @RequireMineScope
    @GetMapping("/api/screen")
    public ScreenView screen(@AuthenticationPrincipal AqjkUser user) {
        return projector.project(guard.resolve(user, null));
    }
}

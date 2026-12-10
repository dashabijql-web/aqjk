package com.xkjt.aqjk.auth.scope;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import com.xkjt.aqjk.auth.AqjkUser;

/**
 * 启动自检：漏标、多标、假公开、公开清单多放行 / 用通配、路径不在 /api/ 下、按矿取数的接口没有账号参数，服务都起不来（第十轮 1-3、5-1）。
 */
class ApiAnnotationCheckTest {

    @RestController
    static class Good {
        @RequireMineScope @GetMapping("/api/good") public String a(@AuthenticationPrincipal AqjkUser u) { return ""; }
        @PublicEndpoint @GetMapping("/api/open") public String b() { return ""; }
        @SessionEndpoint @GetMapping("/api/mine") public String c() { return ""; }
    }

    @RestController
    static class Missing {
        @GetMapping("/api/forgot") public String a() { return ""; }
    }

    @RestController
    @SessionEndpoint
    static class Double {
        @AdminOnly @GetMapping("/api/double") public String a() { return ""; }
    }

    @RestController
    static class FakePublic {
        @PublicEndpoint @GetMapping("/api/secret") public String a() { return ""; }
    }

    /** 忘了写 /api/ 前缀：不受 /api 的规则管，任何登录的人都能调。 */
    @RestController
    static class NotApi {
        @SessionEndpoint @GetMapping("/export/alarms") public String a() { return ""; }
    }

    /** 标了按矿取数，却没拿账号：多半直接把全部矿的数据返回了。 */
    @RestController
    static class Leak {
        @RequireMineScope @GetMapping("/api/leak") public String a() { return ""; }
    }

    @Configuration
    @EnableWebMvc
    static class Mvc {
    }

    private WebApplicationContextRunner with(Class<?> c, String... publicApi) {
        return new WebApplicationContextRunner().withUserConfiguration(Mvc.class, c)
                .withBean(ApiAnnotationCheck.class, () -> new ApiAnnotationCheck(List.of(publicApi)));
    }

    @Test
    void 标对了能起() {
        with(Good.class, "/api/open").run(ctx -> assertThat(ctx).hasNotFailed());
    }

    @Test
    void 漏标多标假公开都起不来() {
        with(Missing.class).run(ctx -> assertThat(ctx).getFailure().hasMessageContaining("/api/forgot").hasMessageContaining("没标"));
        with(Double.class).run(ctx -> assertThat(ctx).getFailure().hasMessageContaining("标了多个"));
        with(FakePublic.class).run(ctx -> assertThat(ctx).getFailure().hasMessageContaining("PUBLIC_API"));
    }

    @Test
    void 公开清单多放行或用通配都起不来() {
        with(Good.class, "/api/open", "/api/auth/state").run(ctx -> assertThat(ctx).getFailure()
                .hasMessageContaining("/api/auth/state").hasMessageContaining("多放行"));
        with(Good.class, "/api/open", "/api/auth/**").run(ctx -> assertThat(ctx).getFailure().hasMessageContaining("通配"));
    }

    @Test
    void 路径不在api下起不来() {
        with(NotApi.class).run(ctx -> assertThat(ctx).getFailure().hasMessageContaining("/export/alarms").hasMessageContaining("不在 /api/ 下"));
    }

    @Test
    void 按矿取数的接口没有账号参数起不来() {
        with(Leak.class).run(ctx -> assertThat(ctx).getFailure().hasMessageContaining("/api/leak").hasMessageContaining("AqjkUser"));
    }
}

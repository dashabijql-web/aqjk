package com.xkjt.aqjk.auth.scope;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/** 启动自检：/api/** 接口漏标、多标、@PublicEndpoint 不在公开清单里，服务起不来。 */
class ApiAnnotationCheckTest {

    @RestController
    static class Good {
        @RequireMineScope @GetMapping("/api/good") public String a() { return ""; }
        @GetMapping("/not-api") public String b() { return ""; }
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

    @Configuration
    @EnableWebMvc
    static class Base {
        @Bean ApiAnnotationCheck check() { return new ApiAnnotationCheck(); }
    }

    private WebApplicationContextRunner with(Class<?> c) {
        return new WebApplicationContextRunner().withUserConfiguration(Base.class, c);
    }

    @Test
    void 标对了能起() {
        with(Good.class).run(ctx -> assertThat(ctx).hasNotFailed());
    }

    @Test
    void 漏标多标假公开都起不来() {
        with(Missing.class).run(ctx -> assertThat(ctx).getFailure().hasMessageContaining("/api/forgot").hasMessageContaining("没标"));
        with(Double.class).run(ctx -> assertThat(ctx).getFailure().hasMessageContaining("标了多个"));
        with(FakePublic.class).run(ctx -> assertThat(ctx).getFailure().hasMessageContaining("PUBLIC_API"));
    }
}

package com.xkjt.aqjk.auth;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.RememberMeAuthenticationProvider;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.session.HttpSessionEventPublisher;

import com.xkjt.aqjk.local.LocalDb;

import tools.jackson.databind.json.JsonMapper;

/**
 * 登录和权限（A1a，设计照 docs/布局评审-Gemini-第八轮.md + 末尾"用户的决定"；写法照 Spring Security 7.2，见计划 A1a 第 1 步）。
 *
 * <p>页面是单页应用：登录页（地图背景 + 登录框）在公开的 index.html 和 assets/ 里，<b>登录后才给</b>的是
 * assets/app/（首页、演示数据，前端打包时分出去的）、voice/（语音包，念的是真实测点位置）和 /api/**（除了下面几个公开的）。
 * 没登录一律 401 + JSON 原因码，不跳转。
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    /** 不用登录的接口（也要在接口上标 @PublicEndpoint，两边对不上服务起不来）。登录、退出是过滤器处理的，不在这里。 */
    public static final String[] PUBLIC_API = { "/api/health", "/api/auth/me", "/api/auth/password" };

    /** 登录页要用的公开文件。assets/app/ 不在里面（前端打包时把登录后才用的代码放那里）。 */
    static final String[] PUBLIC_STATIC = { "/", "/index.html", "/favicon.ico", "/assets/**", "/fonts/**", "/geo/**", "/error" };

    @Bean(destroyMethod = "close")
    LocalDb localDb(AuthProperties p) {
        return LocalDb.open(Path.of(p.dbFile()));
    }

    @Bean
    UserRepo userRepo(LocalDb db) { return new UserRepo(db); }

    @Bean
    AuditLog auditLog(LocalDb db) { return new AuditLog(db); }

    @Bean
    LoginGuard loginGuard(LocalDb db, AuditLog audit, AuthProperties p) { return new LoginGuard(db, audit, p); }

    @Bean
    RememberMeTokens rememberMeTokens(LocalDb db) { return new RememberMeTokens(db); }

    /** 定义成 bean 也是为了让 Spring Boot 不再自己建一个"内存账号 + 随机密码"。 */
    @Bean
    AqjkUserDetailsService userDetailsService(UserRepo users, AuthProperties p) { return new AqjkUserDetailsService(users, p); }

    /** CSRF 令牌放 Cookie（XSRF-TOKEN，前端要读，所以不是 HttpOnly）——和 csrf.spa() 自己建的一样，单独建是为了退出时能直接发新令牌。 */
    @Bean
    CookieCsrfTokenRepository csrfTokenRepository(AuthProperties p) {
        CookieCsrfTokenRepository repo = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repo.setCookieCustomizer(c -> {
            c.sameSite("Lax");
            if (p.secureCookie()) c.secure(true);
        });
        return repo;
    }

    @Bean
    AuthJson authJson(JsonMapper json, AuditLog audit, AuthProperties p, CookieCsrfTokenRepository csrf) { return new AuthJson(json, audit, p, csrf); }

    /** 同时登录几处：会话登记表；会话销毁时要靠 HttpSessionEventPublisher 通知它。 */
    @Bean
    SessionRegistry sessionRegistry() { return new SessionRegistryImpl(); }

    @Bean
    HttpSessionEventPublisher httpSessionEventPublisher() { return new HttpSessionEventPublisher(); }

    @Bean
    SessionGuardFilter sessionGuardFilter(UserRepo users, AuditLog audit, AuthJson json, AuthProperties p) {
        return new SessionGuardFilter(users, audit, json, p);
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, UserRepo users, LoginGuard guard, AuditLog audit,
                                            RememberMeTokens tokens, AqjkUserDetailsService uds, AuthJson json,
                                            SessionRegistry registry, SessionGuardFilter guardFilter, AuthProperties p,
                                            CookieCsrfTokenRepository csrfRepo) {
        // 记住我的 key 只用来给"记住我登录"的凭据签名（令牌本身在 SQLite），每次启动随机即可，不进配置
        byte[] k = new byte[24];
        new SecureRandom().nextBytes(k);
        String key = Base64.getEncoder().encodeToString(k);
        AqjkRememberMeServices rememberMe = new AqjkRememberMeServices(key, uds, tokens, audit, p);

        // 认证只走这两个，不挂全局的上级（否则上级会用自己的"账号或密码错误"盖掉我们的原因码）
        ProviderManager manager = new ProviderManager(new LoginAuthenticator(users, guard, audit, p), new RememberMeAuthenticationProvider(key));

        http
            .authenticationManager(manager)
            .authorizeHttpRequests(a -> a
                .requestMatchers("/assets/app/**").authenticated()
                .requestMatchers(PUBLIC_STATIC).permitAll()
                .requestMatchers(PUBLIC_API).permitAll()
                .anyRequest().authenticated())
            .formLogin(f -> f
                .loginPage("/")
                .loginProcessingUrl("/api/auth/login")
                .usernameParameter("username")
                .passwordParameter("password")
                .successHandler(json::loginSuccess)
                .failureHandler(json::loginFailure)
                .permitAll())
            .rememberMe(r -> r.rememberMeServices(rememberMe).key(key))
            .logout(l -> l
                .logoutUrl("/api/auth/logout")
                .logoutSuccessHandler(json::logoutSuccess)
                .deleteCookies("JSESSIONID"))
            // spa()：令牌放 Cookie、请求头带明文或 Xor 编码的都认（7.0 起官方提供）；仓库换成上面那个（同一种），退出时要用
            .csrf(c -> c.spa().csrfTokenRepository(csrfRepo))
            .sessionManagement(s -> s
                .sessionFixation(f -> f.changeSessionId())
                .sessionConcurrency(c -> c
                    .maximumSessions(auth -> auth.getPrincipal() instanceof AqjkUser u ? u.maxSessions() : 1)
                    .maxSessionsPreventsLogin(false)
                    .sessionRegistry(registry)
                    .expiredSessionStrategy(json::kicked)))
            .exceptionHandling(e -> e
                .authenticationEntryPoint(json::unauthorized)
                .accessDeniedHandler(json::denied))
            // 单页应用不需要"登录后跳回原来那页"；也免得没登录的请求在服务器上建会话
            .requestCache(c -> c.disable())
            // 看 1920 效果时本机用同源 iframe 套页面（交接"环境现状"）；别的网站不许套
            .headers(h -> h.frameOptions(f -> f.sameOrigin()))
            .addFilterBefore(new IdleTimeoutFilter(audit, p), RememberMeAuthenticationFilter.class)
            .addFilterAfter(guardFilter, RememberMeAuthenticationFilter.class);
        return http.build();
    }
}

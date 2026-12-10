package com.xkjt.aqjk.auth.scope;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.security.access.prepost.PreAuthorize;

/**
 * 业务数据接口：只有 VIEWER / OPERATOR 能调，方法里必须用 {@link MineAccessGuard} 按账号的矿范围取数。
 * {@code /api/**} 的每个接口都必须标这几个注解之一（{@link ApiAnnotationCheck} 启动时检查，漏了起不来）：
 * {@link RequireMineScope}、{@link SessionEndpoint}、{@link AdminOnly}、{@link AuditorOnly}、{@link PublicEndpoint}。
 */
@Target({ ElementType.METHOD, ElementType.TYPE })
@Retention(RetentionPolicy.RUNTIME)
@Documented
@PreAuthorize("hasAnyRole('VIEWER', 'OPERATOR')")
public @interface RequireMineScope {
}

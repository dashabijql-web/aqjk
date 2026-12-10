package com.xkjt.aqjk.auth.scope;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 不用登录就能调（健康检查、当前登录状态、改过期密码）。光标这个不够，路径还得写进
 * {@code SecurityConfig.PUBLIC_API}——两边对不上时 {@link ApiAnnotationCheck} 让服务起不来。
 */
@Target({ ElementType.METHOD, ElementType.TYPE })
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface PublicEndpoint {
}

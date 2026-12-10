package com.xkjt.aqjk.auth.scope;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import com.xkjt.aqjk.auth.SecurityConfig;

/**
 * 启动自检（第八轮第 3 题"第二道防线"）：{@code /api/**} 的每个接口都必须标且只标一个权限注解，
 * 标了 {@link PublicEndpoint} 的路径还必须在 {@link SecurityConfig#PUBLIC_API} 里。不合格服务直接起不来，并列出是哪几个。
 */
@Component
public class ApiAnnotationCheck implements ApplicationListener<ContextRefreshedEvent> {

    static final List<Class<? extends Annotation>> MARKS = List.of(
            RequireMineScope.class, SessionEndpoint.class, AdminOnly.class, AuditorOnly.class, PublicEndpoint.class);

    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        ApplicationContext ctx = event.getApplicationContext();
        List<String> problems = new ArrayList<>();
        Set<String> publicApi = Set.of(SecurityConfig.PUBLIC_API);
        for (RequestMappingHandlerMapping hm : ctx.getBeansOfType(RequestMappingHandlerMapping.class).values()) {
            hm.getHandlerMethods().forEach((info, method) -> {
                for (String path : patterns(info)) {
                    if (!path.startsWith("/api/")) continue;
                    List<String> marks = marksOf(method);
                    if (marks.size() != 1) {
                        problems.add(path + " → " + method.getShortLogMessage() + (marks.isEmpty() ? " 没标权限注解" : " 标了多个：" + marks));
                    } else if (marks.get(0).equals(PublicEndpoint.class.getSimpleName()) && !publicApi.contains(path)) {
                        problems.add(path + " 标了 @PublicEndpoint，但不在 SecurityConfig.PUBLIC_API 里");
                    }
                }
            });
        }
        if (!problems.isEmpty())
            throw new IllegalStateException("接口权限注解检查没过，服务不启动：\n  - " + String.join("\n  - ", problems));
    }

    static Set<String> patterns(RequestMappingInfo info) {
        return info.getPathPatternsCondition() != null ? info.getPathPatternsCondition().getPatternValues()
                : info.getPatternValues();
    }

    static List<String> marksOf(HandlerMethod m) {
        List<String> found = new ArrayList<>();
        for (Class<? extends Annotation> a : MARKS) {
            if (AnnotatedElementUtils.hasAnnotation(m.getMethod(), a) || AnnotatedElementUtils.hasAnnotation(m.getBeanType(), a))
                found.add(a.getSimpleName());
        }
        return found;
    }
}

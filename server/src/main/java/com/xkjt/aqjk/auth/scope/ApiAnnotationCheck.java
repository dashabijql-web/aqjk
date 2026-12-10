package com.xkjt.aqjk.auth.scope;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.MethodParameter;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.auth.SecurityConfig;

/**
 * 启动自检（第八轮第 3 题"第二道防线"，第十轮 1-3、5-1 加严）。只查我们自己包（{@code com.xkjt.aqjk}）里的控制器
 * （Spring Boot 自带的 /error 不算）。不合格服务直接起不来，并列出是哪几个：
 * <ul>
 * <li>每个接口的路径都必须在 {@code /api/} 下（漏了前缀的接口不受 /api 的规则管）</li>
 * <li>每个接口都必须标且只标一个权限注解</li>
 * <li>{@link PublicEndpoint} 和 {@link SecurityConfig#PUBLIC_API} 两边完全对上：标了的必须在清单里，清单里的必须有接口标了；
 *     清单里不许有通配（{@code *}、<code>{…}</code>）</li>
 * <li>标了 {@link RequireMineScope} 的方法参数里必须有 {@code @AuthenticationPrincipal AqjkUser}（要按账号的矿取数）。
 *     方法体里有没有真的调 {@link MineAccessGuard} 查不出来，靠 A2 的 ArchUnit 和测试</li>
 * </ul>
 */
@Component
public class ApiAnnotationCheck implements ApplicationListener<ContextRefreshedEvent> {

    static final List<Class<? extends Annotation>> MARKS = List.of(
            RequireMineScope.class, SessionEndpoint.class, AdminOnly.class, AuditorOnly.class, PublicEndpoint.class);
    static final String OUR_PACKAGE = "com.xkjt.aqjk.";

    private final Set<String> publicApi;

    public ApiAnnotationCheck() {
        this(List.of(SecurityConfig.PUBLIC_API));
    }

    /** 测试用：换一份公开清单（测试里的上下文没有 /api/health 这些接口，用正式清单会报"清单里的没有接口"）。 */
    ApiAnnotationCheck(Collection<String> publicApi) {
        this.publicApi = Set.copyOf(publicApi);
    }

    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        ApplicationContext ctx = event.getApplicationContext();
        List<String> problems = new ArrayList<>();
        Set<String> publicSeen = new HashSet<>();
        for (String p : new TreeSet<>(publicApi))
            if (p.contains("*") || p.contains("{")) problems.add("SecurityConfig.PUBLIC_API 里不许用通配：" + p);
        for (RequestMappingHandlerMapping hm : ctx.getBeansOfType(RequestMappingHandlerMapping.class).values()) {
            hm.getHandlerMethods().forEach((info, method) -> {
                if (!method.getBeanType().getName().startsWith(OUR_PACKAGE)) return;
                List<String> marks = marksOf(method);
                for (String path : patterns(info)) {
                    String where = path + " → " + method.getShortLogMessage();
                    if (!path.startsWith("/api/")) problems.add(where + " 路径不在 /api/ 下");
                    if (marks.size() != 1) {
                        problems.add(where + (marks.isEmpty() ? " 没标权限注解" : " 标了多个：" + marks));
                    } else if (marks.get(0).equals(PublicEndpoint.class.getSimpleName())) {
                        if (publicApi.contains(path)) publicSeen.add(path);
                        else problems.add(where + " 标了 @PublicEndpoint，但不在 SecurityConfig.PUBLIC_API 里");
                    } else if (marks.get(0).equals(RequireMineScope.class.getSimpleName()) && !hasUserParam(method)) {
                        problems.add(where + " 标了 @RequireMineScope，但参数里没有 @AuthenticationPrincipal AqjkUser（要按账号的矿取数）");
                    }
                }
            });
        }
        for (String p : new TreeSet<>(publicApi))
            if (!publicSeen.contains(p) && !p.contains("*") && !p.contains("{"))
                problems.add("SecurityConfig.PUBLIC_API 里的 " + p + " 没有标 @PublicEndpoint 的接口（多放行了一个路径）");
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

    static boolean hasUserParam(HandlerMethod m) {
        for (MethodParameter p : m.getMethodParameters())
            if (AqjkUser.class.isAssignableFrom(p.getParameterType()) && p.hasParameterAnnotation(AuthenticationPrincipal.class)) return true;
        return false;
    }
}

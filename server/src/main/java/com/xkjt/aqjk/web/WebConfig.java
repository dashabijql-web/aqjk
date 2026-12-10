package com.xkjt.aqjk.web;

import java.util.concurrent.TimeUnit;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 页面由 jar 里的 static/ 提供（打包时从 web/dist 拷进来）。缓存分三种：
 * <ul>
 * <li>{@code /assets/*}（登录页的 js、css、字体，公开）：文件名带哈希，内容变了文件名就变，长期缓存</li>
 * <li>{@code /assets/app/**}（首页、演示数据）、{@code /voice/**}（语音包）：登录后才给，<b>每次向服务器确认、只许浏览器自己存</b>
 *     （no-cache + private）。退出后浏览器缓存里的旧文件也要先过登录检查才能用；中间有代理也不许替别人存（第十轮 1-1）。
 *     没变时服务器回 304，不重传</li>
 * <li>其余（index.html、地图）：每次向服务器确认（application.yml 的 no-cache），没变回 304</li>
 * </ul>
 * 注意：Spring Security 见响应里已经有 Cache-Control 就不再写自己的，所以这里设的就是最终的。
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        CacheControl privateNoCache = CacheControl.noCache().cachePrivate();
        registry.addResourceHandler("/assets/app/**")
                .addResourceLocations("classpath:/static/assets/app/")
                .setCacheControl(privateNoCache);
        registry.addResourceHandler("/voice/**")
                .addResourceLocations("classpath:/static/voice/")
                .setCacheControl(privateNoCache);
        registry.addResourceHandler("/assets/*")
                .addResourceLocations("classpath:/static/assets/")
                .setCacheControl(CacheControl.maxAge(365, TimeUnit.DAYS).cachePublic().immutable());
    }
}

package com.xkjt.aqjk.web;

import java.util.concurrent.TimeUnit;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 页面由 jar 里的 static/ 提供（打包时从 web/dist 拷进来）。
 * assets/ 下是 Vite 打包出来、文件名带哈希的 js / css，内容变了文件名就变，可以放心长期缓存；
 * 其余（index.html、字体、地图、语音包）每次向服务器确认（application.yml 的 no-cache），没变回 304。
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/assets/**")
                .addResourceLocations("classpath:/static/assets/")
                .setCacheControl(CacheControl.maxAge(365, TimeUnit.DAYS).cachePublic().immutable());
    }
}

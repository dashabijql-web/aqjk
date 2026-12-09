package com.xkjt.aqjk;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** 安全监控联网平台后端：给首页等页面提供接口，页面本身也由这里提供（打包时 web/dist 进 jar 的 static/）。 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class AqjkApplication {

    public static void main(String[] args) {
        SpringApplication.run(AqjkApplication.class, args);
    }
}

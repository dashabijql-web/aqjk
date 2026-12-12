package com.xkjt.aqjk;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.xkjt.aqjk.cli.Cli;
import com.xkjt.aqjk.screen.BriefCheck;

/**
 * 徐矿集团安全监控智能管理平台后端：给首页等页面提供接口，页面本身也由这里提供（打包时 web/dist 进 jar 的 static/）。
 * 第一个参数是 init-accounts、user、audit、help 时不起服务，当账号管理命令用（见 {@link Cli}）。
 * 数据库连接都自己建（本机 SQLite 见 LocalDb，A2 的三库 Oracle 连接池），不要 Spring Boot 按 spring.datasource 自动建一个。
 */
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
@ConfigurationPropertiesScan
@EnableScheduling
public class AqjkApplication {

    public static void main(String[] args) {
        if (args.length > 0 && "brief-check".equals(args[0])) {
            System.exit(BriefCheck.run(args, System.getenv("AQJK_CHECK_ENDPOINT"), System.getenv("AQJK_CHECK_MODEL"), System.out));
            return;
        }
        if (Cli.handles(args)) System.exit(Cli.run(args));
        SpringApplication.run(AqjkApplication.class, args);
    }
}

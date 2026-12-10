package com.xkjt.aqjk.config;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.config.AqjkProperties.Db;
import com.xkjt.aqjk.config.AqjkProperties.Mine;

/**
 * 启动时把三个库的连接配置定下来并检查：配置里写了就用配置的（128.4），没写而且给了交接 md 就从 md 读（Mac 开发）。
 * 缺了哪个库、矿配错了库，直接启动失败并说清楚缺什么——不带着残缺配置跑起来。
 */
@Component
public class DbSettings {

    private static final Logger log = LoggerFactory.getLogger(DbSettings.class);
    private static final Pattern MINE_CODE = Pattern.compile("\\d{12}");
    private static final Pattern SCHEMA = Pattern.compile("[A-Z][A-Z0-9_]{0,29}");

    /**
     * 一个库最终用的连接。
     *
     * @param schema 表的主人（大写），SQL 里的表名都写成 {@code 主人.表名}
     */
    public record Conn(String key, String name, String url, String username, String password, String schema) {
        @Override
        public String toString() {
            return "Conn[key=" + key + ", name=" + name + ", url=" + url + ", username=" + username + ", schema=" + schema
                    + ", password=***]";
        }
    }

    private final Map<String, Conn> conns;

    public DbSettings(AqjkProperties props) {
        Map<String, Db> dbs = props.dbs() == null ? Map.of() : props.dbs();
        Map<String, HandoffMd.Row> md = props.handoffMd() == null || props.handoffMd().isBlank()
                ? Map.of() : HandoffMd.read(Path.of(props.handoffMd()));

        Map<String, Conn> result = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, Db> e : dbs.entrySet()) {
            String key = e.getKey();
            Db d = e.getValue();
            String url = d.url(), user = d.username(), pwd = d.password();
            String from = "配置";
            if (blank(url) && !blank(d.handoffRow()) && !md.isEmpty()) {
                HandoffMd.Row row = md.get(d.handoffRow());
                if (row == null) {
                    problems.add(key + "：交接 md 里找不到\"" + d.handoffRow() + "\"这一行");
                    continue;
                }
                url = row.url();
                user = row.username();
                pwd = row.password();
                from = "交接 md";
            }
            if (blank(url) || blank(user) || blank(pwd)) {
                problems.add(key + "（" + d.name() + "）：url / username / password 没配全");
                continue;
            }
            String schema = (blank(d.schema()) ? user : d.schema()).trim().toUpperCase(java.util.Locale.ROOT);
            if (!SCHEMA.matcher(schema).matches()) {
                problems.add(key + "（" + d.name() + "）：表的主人 schema 不像 Oracle 用户名：" + schema);
                continue;
            }
            result.put(key, new Conn(key, d.name(), url, user, pwd, schema));
            log.info("库 {}（{}）：{}，账号 {}，表在 {} 下，来自{}", key, d.name(), url, user, schema, from);
        }
        if (result.isEmpty() && problems.isEmpty()) problems.add("一个库都没配（aqjk.dbs）");

        List<Mine> mines = props.mines() == null ? List.of() : props.mines();
        for (Mine m : mines) {
            if (m.code() == null || !MINE_CODE.matcher(m.code()).matches())
                problems.add("矿 " + m.name() + " 的编码不是 12 位数字：" + m.code());
            if (!dbs.containsKey(m.db()))
                problems.add("矿 " + m.name() + " 配的库 " + m.db() + " 不在 aqjk.dbs 里");
        }

        if (!problems.isEmpty()) {
            throw new IllegalStateException("配置有问题，启动不了：\n  - " + String.join("\n  - ", problems)
                    + "\n128.4 上库的连接写在服务目录的 config/application.yml（样子见 server/config-example/）；"
                    + "Mac 上在 server 目录里用 --spring.profiles.active=dev 运行，会从项目根目录的交接 md 读。");
        }
        this.conns = Collections.unmodifiableMap(result);
    }

    /** 库的键（xj / sg / tg）→ 连接。 */
    public Map<String, Conn> all() {
        return conns;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}

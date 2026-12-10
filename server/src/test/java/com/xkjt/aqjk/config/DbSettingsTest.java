package com.xkjt.aqjk.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xkjt.aqjk.config.AqjkProperties.Db;
import com.xkjt.aqjk.config.AqjkProperties.Mine;

class DbSettingsTest {

    @TempDir Path dir;

    private Path md() throws IOException {
        // 和真交接 md 同一个格式（假地址、假账号）
        return Files.writeString(dir.resolve("交接.md"), String.join("\n",
                "## 数据库",
                "| 项目 | 地址 | SID | 用户名 | 密码 |",
                "|---|---|---|---|---|",
                "| 新疆联网（新疆库） | `jdbc:oracle:thin:@1.1.1.1:1521:ORCL` | ORCL | `u_xj` | `p_xj` |",
                "| 托管矿井 | `jdbc:oracle:thin:@3.3.3.3:1522:ORCL` | ORCL | u_tg | p_tg |",
                ""));
    }

    private static AqjkProperties props(String md, Map<String, Db> dbs, List<Mine> mines) {
        return new AqjkProperties(md, dbs, mines, null, java.util.List.of());
    }

    @Test
    void 开发时从交接md读() throws IOException {
        Map<String, Db> dbs = new LinkedHashMap<>();
        dbs.put("tg", new Db("托管库", null, null, null, "托管矿井", null));
        DbSettings s = new DbSettings(props(md().toString(), dbs, List.of(new Mine("141026014453", "玉华", "tg", "tg", null))));
        DbSettings.Conn c = s.all().get("tg");
        assertThat(c.url()).isEqualTo("jdbc:oracle:thin:@3.3.3.3:1522:ORCL");
        assertThat(c.username()).isEqualTo("u_tg");
        assertThat(c.password()).isEqualTo("p_tg");
        assertThat(c.toString()).doesNotContain("p_tg");
    }

    @Test
    void 配置里写了就不读md() throws IOException {
        Map<String, Db> dbs = Map.of("tg", new Db("托管库", "jdbc:oracle:thin:@9.9.9.9:1522:ORCL", "u", "p", "托管矿井", null));
        DbSettings s = new DbSettings(props(md().toString(), dbs, List.of()));
        assertThat(s.all().get("tg").url()).contains("9.9.9.9");
    }

    @Test
    void 缺库或矿配错库就启动失败() throws IOException {
        Map<String, Db> dbs = new LinkedHashMap<>();
        dbs.put("xj", new Db("新疆库", null, null, null, null, null));
        dbs.put("sg", new Db("陕甘库", null, null, null, "新疆联网（陕甘库，主库）", null));
        List<Mine> mines = List.of(new Mine("12345", "某矿", "xj", "zz", null));
        assertThatThrownBy(() -> new DbSettings(props(md().toString(), dbs, mines)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("xj（新疆库）：url / username / password 没配全")
                .hasMessageContaining("交接 md 里找不到\"新疆联网（陕甘库，主库）\"")
                .hasMessageContaining("编码不是 12 位数字")
                .hasMessageContaining("配的库 zz 不在 aqjk.dbs 里");
    }

    @Test
    void md找不到时说清楚是哪个文件() {
        Map<String, Db> dbs = Map.of("tg", new Db("托管库", null, null, null, "托管矿井", null));
        assertThatThrownBy(() -> new DbSettings(props(dir.resolve("没有.md").toString(), dbs, List.of())))
                .hasMessageContaining("读不了交接 md");
    }
}

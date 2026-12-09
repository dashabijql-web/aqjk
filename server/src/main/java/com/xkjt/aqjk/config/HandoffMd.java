package com.xkjt.aqjk.config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 只在 Mac 开发时用：从项目交接 md 的数据库表里取连接（和 tools/Q.java 同一个读法）。
 * 表头是"| 项目 | 地址 | SID | 用户名 | 密码 |"，地址一格就是 JDBC URL，格子里的反引号去掉。
 */
final class HandoffMd {

    /** md 表里一行：地址（JDBC URL）、用户名、密码。 */
    record Row(String url, String username, String password) {
        @Override
        public String toString() {
            return "Row[url=" + url + ", username=" + username + ", password=***]";
        }
    }

    private HandoffMd() {}

    /** 读出 md 里所有表格行，按第一格（如"新疆联网（新疆库）"）索引；不够 5 格的行跳过。 */
    static Map<String, Row> read(Path md) {
        List<String> lines;
        try {
            lines = Files.readAllLines(md, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("读不了交接 md：" + md.toAbsolutePath().normalize(), e);
        }
        Map<String, Row> rows = new LinkedHashMap<>();
        for (String line : lines) {
            String t = line.trim();
            if (!t.startsWith("|")) continue;
            String[] cells = t.replaceAll("^\\||\\|$", "").split("\\|", -1);
            if (cells.length < 5) continue;
            for (int i = 0; i < cells.length; i++) cells[i] = cells[i].trim().replace("`", "");
            rows.putIfAbsent(cells[0], new Row(cells[1], cells[3], cells[4]));
        }
        return rows;
    }
}

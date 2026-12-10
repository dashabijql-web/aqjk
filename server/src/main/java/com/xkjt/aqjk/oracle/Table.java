package com.xkjt.aqjk.oracle;

/**
 * 一个查得到的表。只有 {@link TableCatalog} 能造（构造方法包内私有）：表名正则校验过、又在库里查得到的名单上，
 * 所以拼进 SQL 是安全的。SQL 里的表名一律用 {@link #name()}（带表的主人，如 {@code XJLW.SENSOR_INFO}），不要自己拼字符串。
 */
public final class Table {

    private final String schema;
    private final String bare;

    Table(String schema, String bare) {
        this.schema = schema;
        this.bare = bare;
    }

    /** 写进 SQL 的名字：{@code 主人.表名}（新平台用单独的只读账号登录，表不在自己名下）。 */
    public String name() {
        return schema + "." + bare;
    }

    /** 不带主人的表名（日志用）。 */
    public String bare() {
        return bare;
    }

    @Override
    public String toString() {
        return name();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Table t && t.schema.equals(schema) && t.bare.equals(bare);
    }

    @Override
    public int hashCode() {
        return name().hashCode();
    }
}

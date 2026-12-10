package com.xkjt.aqjk.oracle;

/**
 * 一个查得到的表名。只有 {@link TableCatalog} 能造（构造方法包内私有）：表名正则校验过、又在库里 USER_TABLES 的名单上，
 * 所以拼进 SQL 是安全的。SQL 里的表名一律从这里来，不要自己拼字符串。
 */
public final class Table {

    private final String name;

    Table(String name) {
        this.name = name;
    }

    public String name() {
        return name;
    }

    @Override
    public String toString() {
        return name;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Table t && t.name.equals(name);
    }

    @Override
    public int hashCode() {
        return name.hashCode();
    }
}

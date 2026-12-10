package com.xkjt.aqjk.auth.scope;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 查库的"通行证"：这次请求<b>允许</b>查的矿（12 位编码），按库分好组（第八轮第 3 题"编译期防线"）。
 * 构造器是包内私有的，只有 {@link MineAccessGuard#resolve} 能发——面向用户请求的查库方法第一个参数要求是它，
 * 就不会忘了按账号的矿范围过滤。每条 SQL 都要带 {@code MINE_CODE IN (...)}（陕甘库里有张双楼，按库鉴权会串矿）。
 */
public final class AuthorizedMines {

    private final Set<String> codes;
    private final Map<String, List<String>> byDb;

    AuthorizedMines(Set<String> codes, Map<String, List<String>> byDb) {
        this.codes = Collections.unmodifiableSet(codes);
        Map<String, List<String>> m = new LinkedHashMap<>();
        byDb.forEach((db, list) -> m.put(db, List.copyOf(list)));
        this.byDb = Collections.unmodifiableMap(m);
    }

    /** 允许查的矿编码。 */
    public Set<String> codes() { return codes; }

    /** 库（xj / sg / tg）→ 这个库里允许查的矿。没有矿的库不在里面（不用去查）。 */
    public Map<String, List<String>> byDb() { return byDb; }

    public boolean contains(String mineCode) { return codes.contains(mineCode); }

    @Override
    public String toString() { return "AuthorizedMines" + codes; }
}

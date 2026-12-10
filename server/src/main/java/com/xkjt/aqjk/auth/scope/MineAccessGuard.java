package com.xkjt.aqjk.auth.scope;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.xkjt.aqjk.auth.AqjkUser;
import com.xkjt.aqjk.config.AqjkProperties;

/**
 * 按账号的矿范围发查库通行证（第八轮第 3 题）。范围只从登录时放进会话的 {@link AqjkUser} 取，不信前端。
 * <ul>
 * <li>没指定矿：给账号能看的全部矿（全部矿账号 = 配置里的 11 个矿）</li>
 * <li>指定了矿：每一个都必须在范围里，有一个不在就整个拒绝（不悄悄返回空，免得越权被当成"没数据"）</li>
 * <li>管理员、审计员看不到业务数据，一律拒绝</li>
 * </ul>
 * 按测点查的接口（以后 B 测点历史）要先按内存里的测点表查出测点真正属于哪个矿，再拿那个矿来要通行证，不信前端传的矿。
 */
@Component
public class MineAccessGuard {

    private final Map<String, String> mineDb = new LinkedHashMap<>(); // 矿编码 → 库

    public MineAccessGuard(AqjkProperties props) {
        if (props.mines() != null) props.mines().forEach(m -> mineDb.put(m.code(), m.db()));
    }

    /** 账号能看的矿（配置里有的才算）。 */
    public Set<String> allowed(AqjkUser user) {
        if (user == null || !user.role().business()) return Set.of();
        if (user.allMines()) return new LinkedHashSet<>(mineDb.keySet());
        Set<String> s = new LinkedHashSet<>();
        for (String code : mineDb.keySet()) if (user.mines().contains(code)) s.add(code);
        return s;
    }

    public AuthorizedMines resolve(AqjkUser user, Collection<String> requested) {
        Set<String> allowed = allowed(user);
        String who = user == null ? "未登录" : user.username() + "（" + user.role() + "，" + (user.allMines() ? "全部矿" : "矿 " + user.mines()) + "）";
        if (allowed.isEmpty()) throw new MineAccessDeniedException(who + " 不能看业务数据");
        Set<String> codes;
        if (requested == null || requested.isEmpty()) {
            codes = allowed;
        } else {
            codes = new LinkedHashSet<>();
            List<String> bad = new ArrayList<>();
            for (String c : requested) {
                if (allowed.contains(c)) codes.add(c);
                else bad.add(c);
            }
            if (!bad.isEmpty()) throw new MineAccessDeniedException(who + " 要看 " + bad);
        }
        Map<String, List<String>> byDb = new LinkedHashMap<>();
        for (String c : codes) byDb.computeIfAbsent(mineDb.get(c), k -> new ArrayList<>()).add(c);
        return new AuthorizedMines(codes, byDb);
    }

    /** 只要一个矿。没给矿（null、空串）也是 403，不能变成 500（第十轮 5-2）。 */
    public AuthorizedMines require(AqjkUser user, String mineCode) {
        if (mineCode == null || mineCode.isBlank())
            throw new MineAccessDeniedException((user == null ? "未登录" : user.username()) + " 要看的矿是空的");
        return resolve(user, List.of(mineCode));
    }
}

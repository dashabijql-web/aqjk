package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.oracle.TableCatalog;
import com.xkjt.aqjk.oracle.TableCatalog.Family;
import com.xkjt.aqjk.oracle.TableCatalog.Part;
import com.xkjt.aqjk.screen.Rows.Monitor;

/** 郭家河的读数会落在相邻日表。保留原始测点时间区间，附查只访问名单中已有的表。 */
final class MonitorDays {
    static final String MINE = "610301006605";

    private MonitorDays() {}

    static List<Part> parts(TableCatalog catalog, String mine, LocalDateTime from, LocalDateTime to) {
        var primary = catalog.split(Family.SENSOR_MONITOR, from, to);
        if (!MINE.equals(mine)) return primary;
        var result = new ArrayList<>(primary);
        for (var part : primary) result.addAll(neighbors(catalog, part));
        return result;
    }

    static List<Part> neighbors(TableCatalog catalog, Part primary) {
        var result = new ArrayList<Part>();
        var at = DbTime.parse(primary.from());
        for (int offset : new int[]{-1,1}) {
            catalog.at(Family.SENSOR_MONITOR, at.plusDays(offset)).ifPresent(table ->
                    result.add(new Part(table, table.bare(), primary.from(), primary.to())));
        }
        return result;
    }

    private record Key(String sensor, LocalDateTime time) {}

    /** 补算只补当天没有的同点同秒。邻表之间互相矛盾的读数不选边，历史明细另按原行标记冲突。 */
    static void supplement(List<Monitor> primary, List<Monitor> extra) {
        if (extra.isEmpty()) return;
        Set<Key> skip = new HashSet<>();
        for (var r : primary) if (r.sensor().startsWith(MINE)) skip.add(new Key(r.sensor(),r.time()));
        Map<Key,Monitor> added = new HashMap<>();
        for (var r : extra) {
            if (!r.sensor().startsWith(MINE)) continue;
            var key = new Key(r.sensor(),r.time());
            if (skip.contains(key)) continue;
            var prior = added.putIfAbsent(key,r);
            if (prior != null && !prior.equals(r)) {
                skip.add(key);
                added.remove(key);
            }
        }
        primary.addAll(added.values());
    }
}

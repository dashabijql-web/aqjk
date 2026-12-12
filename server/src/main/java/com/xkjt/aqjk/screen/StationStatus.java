package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.Rows.Station;

/** 以有效测点挂接的站为准。托管库 IS_VALID 全 N，红山同一编码可能有多条 IS_NEW=Y。 */
public record StationStatus(String code, String address, String time, String communication, String power, String note) {
    private static final Comparator<LocalDateTime> TIME = Comparator.nullsFirst(Comparator.naturalOrder());

    static List<StationStatus> forMine(String mine, Set<String> attached, List<Station> rows, LocalDateTime now,
            boolean offline, int windowMinutes) {
        if (rows == null) return null;
        Map<String, Station> latest = new HashMap<>();
        for (Station s : rows) {
            if (!mine.equals(s.mine()) || s.code() == null || !attached.contains(s.code())) continue;
            latest.merge(s.code(), s, StationStatus::newest);
        }
        return attached.stream().sorted().map(code -> {
            Station s = latest.get(code);
            String address = s == null ? null : s.address();
            LocalDateTime t = s == null ? null : s.time();
            String note = offline ? "矿井离线" : s == null ? "未匹配" : t == null ? "未收时间"
                    : t.isBefore(now.minusMinutes(windowMinutes)) ? "数据过期"
                    : t.isAfter(now.plusMinutes(windowMinutes)) ? "时间异常" : null;
            return new StationStatus(code, address, t == null ? null : DbTime.fmt(t),
                    note == null ? communication(s.status()) : null, note == null ? power(s.power()) : null, note);
        }).toList();
    }

    // 同一采集时刻两行冲突的字段不能择一报正常。按字段合并，结果与遍历顺序无关。
    private static Station newest(Station a, Station b) {
        int order = TIME.compare(a.time(), b.time());
        if (order != 0) return order > 0 ? a : b;
        return new Station(a.mine(), a.code(), same(a.address(), b.address()), a.time(), same(a.status(), b.status()), same(a.power(), b.power()));
    }

    private static String same(String a, String b) { return Objects.equals(a, b) ? a : null; }

    // 接入标准附录 B.9、B.10。9、空和标准外的编码一律未知。
    private static String communication(String status) {
        return switch (String.valueOf(status)) {
            case "0" -> "通讯正常";
            case "1" -> "通讯中断";
            case "2" -> "故障";
            default -> "未知";
        };
    }

    private static String power(String power) {
        return switch (String.valueOf(power)) {
            case "0" -> "直流供电";
            case "1" -> "交流供电";
            case "2" -> "电源故障";
            default -> "未知";
        };
    }
}

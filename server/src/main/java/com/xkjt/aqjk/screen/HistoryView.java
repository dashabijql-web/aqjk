package com.xkjt.aqjk.screen;

import java.util.List;

/** 全部明细供分页、导出。plot 为绘图下标，null 表示原样。开关量 until 是连续同状态的最后采样时刻。 */
public record HistoryView(String mineCode, String from, String to, MinePoints.Point point, Double recoverMax, Series series,
        List<String> missingDates, List<Event> events, boolean alarmsLoaded) {
    public record Series(String mode, List<Row> rows, List<Integer> plot, int duplicates, int conflicts, int invalid) {}
    public record Row(String time, String until, Double value, Double min, Double avg, Integer status, String text,
            boolean missing, boolean calibration, boolean conflict, int segment, String reportedTime) {
        Row through(String at) { return new Row(time, at, value, min, avg, status, text, missing, calibration, conflict, segment, reportedTime); }
    }
    public record Event(String id, String mergedFrom, String type, String name, String level, String start, String end, boolean ongoing, Double peak,
            String source, MineReport report, boolean estimated, boolean low) {}
}

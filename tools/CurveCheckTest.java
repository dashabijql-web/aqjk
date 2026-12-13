import java.time.LocalDateTime;
import java.util.*;

/** C 档边界测试，只用合成快照，不连接数据库。 */
public class CurveCheckTest extends CurveCheck {
    static final Mine M = MINES.get(0);
    static final LocalDateTime NOW = time("2027-01-01 00:02:00");
    static final Map<String,Sensor> POINTS = Map.of("P", new Sensor(M.code(), "P", "0001", "", null, null, 0, null, null, null));

    static Alarm event(String type, String start, String end) {
        return new Alarm(M.code(), "P", type, start, end, "", null, null, "MINE", null, 1, false, null, null);
    }
    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        check(time("2026-02-29 03:21:00") == null && time("2026-12-31 24:00:00") == null, "不能自动改日期");
        check(time("2028-02-29 03:21:00") != null, "闰日");
        var data = new Facts();
        String start = "2026-12-31 23:00:00";
        data.open.add(event("007", start, null));
        data.ended.add(event("007", start, "非法结束"));
        data.alarms.add(event("004", "2026-12-31 24:00:00", null));
        var cal = masks(data, POINTS, NOW).get("P");
        check(cal.equals(List.of(new Span(time(start).minusSeconds(30),time(start).plusMinutes(2)))), "无效结束不能延长到现在");
        data.ended.add(event("007", start, "2026-12-31 23:10:00"));
        data.ended.add(event("007", start, "2026-12-31 23:05:00"));
        cal = masks(data, POINTS, NOW).get("P");
        check(cal.size()==1 && cal.get(0).end().equals(time(start).plusMinutes(12)), "有效的较晚结束优先");
        data = new Facts();
        data.open.add(event("004", start, null));
        var span = masks(data, POINTS, NOW).get("P").get(0);
        check(span.end().equals(time(start).plusMinutes(10)), "旧断线时长");
        check(!span.cuts(span.start().minusMinutes(5),span.start()) && !span.cuts(span.end(),span.end().plusMinutes(5)), "端点相接不遮挡");
        var first = NOW.minusHours(23).withMinute(0);
        var ch4 = new ArrayList<Double>(Collections.nCopies(24,null));
        ch4.set(0, .12); ch4.set(22, .14); ch4.set(23, .18);
        Map<String,Object> snapshot = Map.of("ch4Trend",ch4,"coTrend",Collections.nCopies(24,null));
        var slots = List.of(new Slot("P",first.minusSeconds(1),first.plusMinutes(4),2),
                new Slot("P",first,first.plusMinutes(5),.12), new Slot("P",span.start(),span.start().plusMinutes(5),1),
                new Slot("P",span.end(),span.end().plusMinutes(5),.14), new Slot("P",NOW,NOW.plusMinutes(5),.17));
        var masks = masks(data, POINTS, NOW);
        check(compareSlots(M,snapshot,first,POINTS,masks,slots)==0,"跨年整点和当前小时下界");
        ch4.set(23,.16); ch4.set(3,0d); ch4.set(0,null);
        check(compareSlots(M,snapshot,first,POINTS,masks,slots)==3,"应识别低于下界、多值、缺值");
        System.out.println("C 档合成样例通过，第二组预期三处差异");
    }
}

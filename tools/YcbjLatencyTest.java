import java.time.LocalDateTime;
import java.util.List;

/** 本机合成数据测试，不连接数据库。 */
public class YcbjLatencyTest extends YcbjLatency {
    public static void main(String[] args) {
        var t=LocalDateTime.of(2026,12,13,10,0);
        var old=new Key("a","s","001",t.minusMinutes(2));
        var fresh=new Key("a","s","001",t.plusSeconds(18));
        var other=new Key("b","s","001",t.plusSeconds(18));
        var tracker=new Track();
        var initial=new Sample(old,null);
        if (!tracker.observe(t,List.of(initial)).isEmpty()) throw new AssertionError("初次读取不能算新报");
        var open=new Sample(fresh,null);
        var done=new Sample(old,t.plusSeconds(3));
        if (!tracker.observe(t.plusSeconds(15),List.of(open,done,initial,open)).equals(
                List.of(new Observation("start",-3),new Observation("end",12)))) throw new AssertionError("时差和结束");
        var closed=new Sample(other,t.plusSeconds(20));
        if (!tracker.observe(t.plusSeconds(30),List.of(done,closed,closed)).equals(
                List.of(new Observation("start",12),new Observation("end",10)))) throw new AssertionError("首见已结束和同码分矿");
        if (!tracker.observe(t.plusSeconds(45),List.of(done,initial,closed)).isEmpty()) throw new AssertionError("重传");
        if (!tracker.observe(t.plusSeconds(60),List.of(new Sample(fresh,t.plusSeconds(30)))).equals(
                List.of(new Observation("end",30)))) throw new AssertionError("后续结束只追加结束时差");
        System.out.println("YCBJ 采样去重、时差、分矿、开始和结束测试通过");
    }
}

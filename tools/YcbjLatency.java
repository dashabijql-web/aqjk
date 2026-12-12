import java.io.PrintWriter;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;

/** 只读。量首次看见一条矿报开始或结束时，库时钟与矿方所写时间的差。 */
public class YcbjLatency extends Reconcile {
    static final long INTERVAL = Duration.ofSeconds(15).toNanos();
    record Key(String mine, String sensor, String type, LocalDateTime start) {}
    record Sample(Key key, LocalDateTime end) {}
    record Observation(String phase, long seconds) {}

    static class Track {
        final Set<Key> opened = new HashSet<>(), closed = new HashSet<>();
        boolean baseline;
        List<Observation> observe(LocalDateTime now, List<Sample> rows) {
            List<Observation> out = new ArrayList<>();
            for (var row : rows) {
                var key = row.key();
                if (opened.add(key) && baseline)
                    out.add(new Observation("start",Duration.between(key.start(),now).getSeconds()));
                if (row.end()!=null && closed.add(key) && baseline)
                    out.add(new Observation("end",Duration.between(row.end(),now).getSeconds()));
            }
            baseline=true;
            return out;
        }
    }

    private static LocalDateTime parseTime(String s) {
        if (s==null || s.isBlank()) return null;
        var time = LocalDateTime.parse(s.trim(),F);
        if (!time.format(F).equals(s.trim())) throw new IllegalArgumentException("日期无效");
        return time;
    }

    static void poll(String db, Connection c, Track track, PrintWriter out, long elapsed) throws SQLException {
        try {
            // 第一轮沿用 connect 已开启的只读事务。每轮结束释放快照，避免反复读到同一版。
            if (track.baseline) try (var st=c.createStatement()) {
                st.setQueryTimeout(10);
                st.execute("SET TRANSACTION READ ONLY");
            }
            LocalDateTime now;
            try (var st=c.createStatement()) {
                st.setQueryTimeout(10);
                try (var rs=st.executeQuery("select to_char(sysdate,'yyyy-mm-dd hh24:mi:ss') from dual")) {
                    if (!rs.next()) throw new SQLException("缺少库时间");
                    now=parseTime(rs.getString(1));
                }
            }
            List<Sample> rows = new ArrayList<>();
            int invalid = 0;
            var mines=MINES.stream().filter(m->m.db().equals(db)).map(Mine::code).toList();
            var marks=String.join(",", Collections.nCopies(mines.size(),"?"));
            for (int year=now.minusDays(1).getYear(); year<=now.getYear(); year++) {
                String sql="select /*+ INDEX(a (UPDATETIME)) */ a.MINE_CODE,a.SENSOR_CODE,a.EXCEPTION_TYPE,a.STARTTIME,a.ENDTIME from "
                        + OWNER.get(db)+".SENSOR_ALARM_"+year+" a where a.UPDATETIME>=? and a.UPDATETIME<? and a.MINE_CODE in ("+marks+")";
                try (var st=c.prepareStatement(sql)) {
                    st.setQueryTimeout(10);
                    st.setFetchSize(500);
                    st.setString(1,now.minusMinutes(30).format(F));
                    st.setString(2,"2999-12-31 23:59:59");
                    for (int i=0;i<mines.size();i++) st.setString(i+3,mines.get(i));
                    try (var rs=st.executeQuery()) {
                        while (rs.next()) {
                            try {
                                var start=parseTime(rs.getString(4));
                                var end=parseTime(rs.getString(5));
                                if (start==null || end!=null && end.isBefore(start)) {invalid++;continue;}
                                rows.add(new Sample(new Key(rs.getString(1),rs.getString(2),rs.getString(3),start),end));
                            } catch (DateTimeException | IllegalArgumentException e) {invalid++;}
                        }
                    }
                }
            }
            for (var o : track.observe(now,rows))
                out.printf("%s\t%s\t%d\t%s\t%d%n",db,now.format(F),elapsed,o.phase(),o.seconds());
            out.printf("%s\t%s\t%d\tpoll\t%d%n",db,now.format(F),elapsed,invalid);
            if (out.checkError()) throw new IllegalStateException("写采样文件失败");
        } finally {c.rollback();}
    }

    public static void main(String[] args) throws Exception {
        if (args.length!=2) throw new IllegalArgumentException("分钟数 输出文件");
        int minutes=Integer.parseInt(args[0]);
        if (minutes<1 || minutes>180) throw new IllegalArgumentException("采样时长 1 至 180 分钟");
        Path file=Path.of(args[1]).toAbsolutePath();
        if (file.getParent().toRealPath().startsWith(Path.of("").toRealPath())) throw new IllegalArgumentException("请输出到仓库外");
        Map<String,Connection> connections=new LinkedHashMap<>();
        Map<String,Track> tracks=new HashMap<>();
        try (var out=new PrintWriter(Files.newBufferedWriter(file,StandardOpenOption.CREATE_NEW))) {
            out.println("db\tseen_db\telapsed_ms\tphase\tseconds_or_invalid_rows");
            for (String db : List.of("sg","tg","xj")) {
                connections.put(db,connect(db));
                tracks.put(db,new Track());
            }
            long start=System.nanoTime(), duration=Duration.ofMinutes(minutes).toNanos();
            for (long target=0; ; target+=INTERVAL) {
                long remaining=target-(System.nanoTime()-start);
                if (remaining>0) java.util.concurrent.TimeUnit.NANOSECONDS.sleep(remaining);
                boolean last=System.nanoTime()-start>=duration;
                for (var e : connections.entrySet()) {
                    poll(e.getKey(),e.getValue(),tracks.get(e.getKey()),out,(System.nanoTime()-start)/1_000_000);
                }
                if (last) break;
                target=Math.max(target,((System.nanoTime()-start)/INTERVAL)*INTERVAL);
            }
        } finally {
            for (var c : connections.values()) try {c.close();} catch (SQLException ignored) {}
        }
    }
}

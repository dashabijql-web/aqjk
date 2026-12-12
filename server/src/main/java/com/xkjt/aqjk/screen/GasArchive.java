package com.xkjt.aqjk.screen;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.GasTrial.Batch;
import com.xkjt.aqjk.screen.GasTrial.Row;

/** 逐库逐小时读提取快照。不需要在线数据库，不加载 Python 产出的候选清单。 */
final class GasArchive {
    private final LocalDateTime start;
    private final Path dir;
    private final Map<String,GasScreening> engines = new HashMap<>();
    private final Map<String,Summary> mines = new HashMap<>();
    private static final class Summary {
        final Set<Integer> raw = new HashSet<>(), stats = new HashSet<>();
        final List<GasScreening> points = new ArrayList<>();
    }

    private GasArchive(Path dir, LocalDate end) {
        this.dir = dir;
        start = end.minusDays(30).atStartOfDay();
    }

    static List<Batch> replay(Path dir, List<Mine> configured) throws IOException {
        if (!dir.isAbsolute() || !Files.isDirectory(dir)) throw new IOException("回放目录需为绝对路径");
        var end = LocalDate.parse(Files.readString(dir.resolve("window.txt")).strip());
        var results = new ArrayList<Batch>();
        for (var db : configured.stream().map(Mine::db).distinct().toList()) {
            var archive = new GasArchive(dir,end);
            for (var m : configured) if (db.equals(m.db())) archive.mines.put(m.code(),new Summary());
            archive.read(db);
            archive.mines.forEach((code,s) -> {
                if (s.points.isEmpty()) throw new IllegalArgumentException("缺少本矿有效气体测点");
                var order = Comparator.comparing(Row::time).thenComparing(Row::sensorCode).thenComparing(Row::kind).reversed();
                var batch = new Batch(code,end.minusDays(30).toString(),end.toString(),GasTrial.unreliable(code),s.raw.size(),s.stats.size(),
                        s.points.stream().mapToLong(p -> p.pairs).sum(),s.points.stream().mapToLong(p -> p.triples).sum(),
                        s.points.stream().mapToLong(p -> p.windows).sum(),s.points.stream().flatMap(p -> p.finish().stream()).sorted(order).toList());
                GasTrial.validate(code,batch);
                results.add(batch);
            });
        }
        return results;
    }

    private int seconds(String text) {
        var time = DbTime.parse(text);
        if (time==null) throw new IllegalArgumentException("回放时间无效");
        return Math.toIntExact(Duration.between(start,time).getSeconds());
    }

    private BufferedReader open(String name) throws IOException {
        return new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(dir.resolve(name+".tsv.gz")),65536),StandardCharsets.UTF_8));
    }

    private void read(String db) throws IOException {
        try (var r = open(db+"-points")) {
            for (String line; (line=r.readLine())!=null;) {
                var f = line.split("\t",-1);
                var mine = mines.get(f[0]);
                var unit = f[5].toLowerCase(Locale.ROOT);
                if (mine==null || !f[1].startsWith(f[0]) || engines.containsKey(f[1]) || seconds(f[6])<30*86400
                        || !(f[2].equals("CO") ? unit.equals("ppm") : unit.equals("%") || unit.equals("%ch4")))
                    throw new IllegalArgumentException("气体清单与配置不一致");
                Double limit = OracleSource.parse(f[4]);
                var p = new GasScreening.Point(f[1],f[3],f[2],limit!=null && limit>0 ? limit : null,f[6]);
                var engine = new GasScreening(p,start,30);
                engines.put(f[1],engine);
                mine.points.add(engine);
            }
        }
        try (var r = open(db+"-events")) {
            for (String line; (line=r.readLine())!=null;) {
                var f = line.split("\t",-1);
                engine(f[0]).event(f[1],seconds(f[2]),seconds(f[3]));
            }
        }
        for (int day=-1;day<=30;day++) {
            var date = start.toLocalDate().plusDays(day);
            boolean edge = day<0 || day==30;
            try (var raw = open(db+(edge?"-edge-":"-raw-")+date); var stats = open(db+"-stats-"+date)) {
                var a = new Cursor(raw,false,day);
                var b = new Cursor(stats,true,day);
                int first = day==-1 ? -8 : day*24;
                int last = day==30 ? 721 : day*24+23;
                for (int h=first;h<=last;h++) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("回放停止");
                    a.feed(h);
                    b.feed(h);
                    if (h>=-6) for (var p : engines.values()) p.closeHour(h-1);
                }
                if (a.row!=null || b.row!=null) throw new IllegalArgumentException("回放分区超出日期");
            }
        }
    }

    private GasScreening engine(String code) {
        var p=engines.get(code);
        if (p==null) throw new IllegalArgumentException("未知气体测点");
        return p;
    }

    private final class Cursor {
        final BufferedReader reader;
        final boolean stats;
        final int day;
        String[] row;
        int time;
        Cursor(BufferedReader r, boolean stats, int day) throws IOException {
            reader=r; this.stats=stats; this.day=day;
            advance();
        }
        void advance() throws IOException {
            var line=reader.readLine();
            if (line==null) { row=null; return; }
            row=line.split("\t",-1);
            if (row.length!=(stats?8:4)) throw new IllegalArgumentException("回放列数不符");
            time=seconds(row[1]);
        }
        void feed(int hour) throws IOException {
            while (row!=null && time<(hour+1)*3600) {
                if (time<hour*3600) throw new IllegalArgumentException("回放文件未按小时分段");
                var p=engine(row[0]);
                var code=row[0].substring(0,12);
                if (day>=0 && day<30) {
                    var s=mines.get(code);
                    (stats?s.stats:s.raw).add(day);
                }
                if (stats) {
                    int from = time-(code.equals("141026014453") ? 300 : 0);
                    p.statistic(from,row[2].isBlank()?0:seconds(row[2])-time,OracleSource.parse(row[3]),OracleSource.parse(row[4]),
                            OracleSource.parse(row[5]),row[7].isBlank()?null:seconds(row[7]),row[6].isBlank()?null:row[6]);
                } else {
                    int status;
                    try { status = Integer.parseInt(row[2].strip()); }
                    catch (NumberFormatException e) { status = -1; }
                    p.sample(time,status,OracleSource.parse(row[3]));
                }
                advance();
            }
        }
    }
}

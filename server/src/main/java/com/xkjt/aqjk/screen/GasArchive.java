package com.xkjt.aqjk.screen;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.screen.GasTrial.Batch;

/** 逐库逐小时读提取快照。不需要在线数据库，不加载 Python 产出的候选清单。 */
final class GasArchive {
    private final GasWindow window;
    private final Path dir;

    private GasArchive(Path dir, GasWindow window) {
        this.dir = dir;
        this.window = window;
    }

    static List<Batch> replay(Path dir, List<Mine> configured) throws IOException {
        if (!dir.isAbsolute() || !Files.isDirectory(dir)) throw new IOException("回放目录需为绝对路径");
        var end = LocalDate.parse(Files.readString(dir.resolve("window.txt")).strip());
        var results = new ArrayList<Batch>();
        for (var db : configured.stream().map(Mine::db).distinct().toList()) {
            var window = new GasWindow(end,30,configured.stream().filter(m -> db.equals(m.db())).toList());
            new GasArchive(dir,window).read(db);
            results.addAll(window.finish());
        }
        return results;
    }

    private BufferedReader open(String name) throws IOException {
        return new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(dir.resolve(name+".tsv.gz")),65536),StandardCharsets.UTF_8));
    }

    private void read(String db) throws IOException {
        try (var r = open(db+"-points")) {
            for (String line; (line=r.readLine())!=null;) {
                var f = line.split("\t",-1);
                window.point(f[0],f[1],f[2],f[3],OracleSource.parse(f[4]),f[5],f[6]);
            }
        }
        try (var r = open(db+"-events")) {
            for (String line; (line=r.readLine())!=null;) {
                var f = line.split("\t",-1);
                window.event(f[0],f[1],window.seconds(f[2]),window.seconds(f[3]));
            }
        }
        for (int day=-1;day<=30;day++) {
            var date = window.start.toLocalDate().plusDays(day);
            boolean edge = day<0 || day==30;
            try (var raw = open(db+(edge?"-edge-":"-raw-")+date); var stats = open(db+"-stats-"+date)) {
                var a = new Cursor(raw,false);
                var b = new Cursor(stats,true);
                int first = day==-1 ? -8 : day*24;
                int last = day==30 ? 721 : day*24+23;
                for (int h=first;h<=last;h++) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("回放停止");
                    a.feed(h);
                    b.feed(h);
                    window.fedHour(h);
                }
                if (a.row!=null || b.row!=null) throw new IllegalArgumentException("回放分区超出日期");
            }
        }
    }

    private final class Cursor {
        final BufferedReader reader;
        final boolean stats;
        String[] row;
        int time;
        Cursor(BufferedReader r, boolean stats) throws IOException {
            reader=r; this.stats=stats;
            advance();
        }
        void advance() throws IOException {
            var line=reader.readLine();
            if (line==null) { row=null; return; }
            row=line.split("\t",-1);
            if (row.length!=(stats?8:4)) throw new IllegalArgumentException("回放列数不符");
            time=window.seconds(row[1]);
        }
        void feed(int hour) throws IOException {
            while (row!=null && time<(hour+1)*3600) {
                if (time<hour*3600) throw new IllegalArgumentException("回放文件未按小时分段");
                if (stats) {
                    window.statistic(row[0],time,row[2].isBlank()?0:window.seconds(row[2])-time,OracleSource.parse(row[3]),OracleSource.parse(row[4]),
                            OracleSource.parse(row[5]),row[7].isBlank()?null:window.seconds(row[7]),row[6].isBlank()?null:row[6]);
                } else window.sample(row[0],time,row[2],OracleSource.parse(row[3]));
                advance();
            }
        }
    }
}

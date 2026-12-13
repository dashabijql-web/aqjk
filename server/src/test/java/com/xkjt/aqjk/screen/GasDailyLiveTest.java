package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import com.xkjt.aqjk.auth.scope.MineAccessGuard;
import com.xkjt.aqjk.config.DbSettings;
import com.xkjt.aqjk.local.LocalDb;
import com.xkjt.aqjk.oracle.OracleDb;
import com.xkjt.aqjk.oracle.OracleProperties;
import com.xkjt.aqjk.screen.GasTrial.Batch;

/** 仅显式指定日期时用开发只读连接，结果只进临时 SQLite。 */
@EnabledIfSystemProperty(named="aqjk.gas.dailyEnd",matches=".+")
class GasDailyLiveTest {
    @Test void 三库单日试算(@TempDir Path dir) throws Exception {
        var props = GasReplayLiveTest.properties();
        var end = LocalDate.parse(System.getProperty("aqjk.gas.dailyEnd"));
        var settings = new DbSettings(props);
        var json = JsonMapper.builder().build();
        var guard = new MineAccessGuard(props);
        try (var local = LocalDb.open(dir.resolve("trial.db"))) {
            var trial = new GasTrial(local,json,props,"","",true);
            var job = new GasDailyJob(trial,null,props,CollectProperties.defaults(),DetectProperties.defaults());
            var batches = new ArrayList<Batch>();
            for (String key : List.of("tg","sg","xj")) {
                var mines = props.mines().stream().filter(m -> key.equals(m.db())).toList();
                try (var db = new OracleDb(settings.all().get(key),OracleProperties.defaults())) {
                    db.refreshTablesAsync("每日试算联测");
                    for (int i=0; i<120 && !db.tables().loaded(); i++) Thread.sleep(100);
                    var results = job.read(db,mines,end);
                    batches.addAll(results);
                    System.out.printf("DAILY %s mines=%d rows=%d%n",key,results.size(),results.stream().mapToInt(b -> b.rows().size()).sum());
                }
            }
            trial.replace(batches);
            assertThat(trial.hasDaily(end)).isTrue();
            for (var b : batches) {
                var scope = guard.require(GasTrialTest.user(b.mineCode()),b.mineCode());
                assertThat(trial.read(scope).batch().equals(b)).isTrue();
            }
            for (String table : List.of("derived_alarm","anomaly_review","gas_trial"))
                assertThat(local.jdbc().queryForObject("select count(*) from "+table,Integer.class)).isZero();
            if (System.getProperty("aqjk.gas.dailyOutput")!=null) {
                var file = Path.of(System.getProperty("aqjk.gas.dailyOutput"));
                if (!file.isAbsolute() || file.startsWith(Path.of("..").toRealPath())) throw new IllegalArgumentException();
                Files.write(file,json.writeValueAsBytes(batches),java.nio.file.StandardOpenOption.CREATE_NEW);
            }
        }
    }
}

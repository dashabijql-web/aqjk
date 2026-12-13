package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.xkjt.aqjk.oracle.Table;
import com.xkjt.aqjk.oracle.TableCatalog;
import com.xkjt.aqjk.oracle.TableCatalog.Family;
import com.xkjt.aqjk.oracle.TableCatalog.Part;
import com.xkjt.aqjk.screen.Rows.Alarm;

class GasReplayWindowTest {
    @Test void 按回放起点取年表_跨年以及缺表() {
        var start = Fx.t("2026-12-10 00:00:00");
        var now = Fx.t("2027-03-14 10:00:00");
        var tables = mock(TableCatalog.class);
        var previous = mock(Table.class);
        var first = new Part(mock(Table.class), "SENSOR_ALARM_2026", null, null);
        var second = new Part(mock(Table.class), "SENSOR_ALARM_2027", null, null);
        var missing = new Part(null, first.name(), null, null);
        when(tables.at(Family.SENSOR_ALARM, start.minusDays(2).minusYears(1))).thenReturn(Optional.of(previous));
        when(tables.split(Family.SENSOR_ALARM, start.minusDays(2), now.plusSeconds(1)))
                .thenReturn(List.of(first, second)).thenReturn(List.of(missing, second));
        assertThat(GasReplayLiveTest.eventTables(tables, start, now)).containsExactly(previous, first.table(), second.table());
        assertThatThrownBy(() -> GasReplayLiveTest.eventTables(tables, start, now))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(first.name());
    }

    @Test void 同刻重传取已结束_遮挡边界含等号_不串矿() throws Exception {
        var start = Fx.t("2027-01-02 00:00:00");
        var rows = new ArrayList<Alarm>();
        try (var c = DriverManager.getConnection("jdbc:sqlite::memory:"); var stmt = c.createStatement()) {
            stmt.execute("create table events (ID,SENSOR_CODE,MINE_CODE,SENSOR_ADDRESS,SENSOR_VALUE_UNIT,EXCEPTION_TYPE,"
                    + "STARTTIME,ENDTIME,MAX_VALUE,UPDATETIME,MIN_VALUE,REASON,HANDLE,ADDTIME)");
            stmt.execute("""
                    insert into events (ID,SENSOR_CODE,MINE_CODE,EXCEPTION_TYPE,STARTTIME,ENDTIME) values
                    ('a','P1','A','004','2026-12-01 00:00:00','2027-01-01 16:45:00'),
                    ('b','P1','A','004','2026-12-01 00:00:00',null),
                    ('c','P2','A','007','2026-12-01 00:00:00','2027-01-01 16:44:59'),
                    ('d','P3','B','005','2027-01-01 12:00:00','2027-01-01 12:10:00'),
                    ('e','P4','C','006','2026-12-01 00:00:00','2027-01-02 15:00:00')
                    """);
            try (var ps = c.prepareStatement(GasReplayLiveTest.EVENT_SQL.formatted("events", "?,?"))) {
                var params = GasReplayLiveTest.eventParams(List.of("A", "B"), start);
                for (int i = 0; i < params.length; i++) ps.setObject(i + 1, params[i]);
                try (var rs = ps.executeQuery()) {
                    var read = OracleSource.alarmInto(rows);
                    while (rs.next()) read.row(rs);
                }
            }
        }
        assertThat(rows).extracting(Alarm::id).containsExactlyInAnyOrder("a", "b", "d");
        var book = new AlarmBook();
        book.replaceAll(rows);
        var events = book.events(s -> null, new SensorRules(Fx.rawRules()));
        assertThat(events).hasSize(2);
        assertThat(events).filteredOn(e -> e.sensor().equals("P1")).singleElement()
                .matches(e -> e.ended() && e.end().equals(start.minusHours(7).minusMinutes(15)));
    }
}

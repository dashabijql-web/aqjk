package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import com.xkjt.aqjk.oracle.Table;
import com.xkjt.aqjk.oracle.TableCatalog;
import com.xkjt.aqjk.oracle.TableCatalog.Family;
import com.xkjt.aqjk.oracle.TableCatalog.Part;
import com.xkjt.aqjk.screen.Rows.Monitor;

class MonitorDaysTest {
    @Test void 补缺去重不覆盖同秒_不采纳邻表冲突或其他矿() {
        var t=Fx.t("2026-12-06 00:00:00");
        var code=Fx.code(Fx.GJH,"0001","T1");
        var current=new Monitor(code,t,0,"1");
        var add=new Monitor(code,t.plusSeconds(1),0,"2");
        var bad=new Monitor(code,t.plusSeconds(2),0,"3");
        var other=new Monitor(Fx.code(Fx.XINAN,"0001","T1"),t,0,"4");
        var rows=new ArrayList<>(List.of(current));
        var extra=List.of(new Monitor(code,t,0,"5"),add,add,bad,new Monitor(code,bad.time(),4,"3"),bad,other);
        MonitorDays.supplement(rows,extra);
        MonitorDays.supplement(rows,extra);
        assertThat(rows).containsExactly(current,add);
    }

    @Test void 只查郭家河可见邻表_保留主表缺失和原时间范围() {
        var catalog=mock(TableCatalog.class);
        var from=Fx.t("2027-01-01 00:00:00");
        var to=from.plusMinutes(5);
        var missing=new Part(null,"SENSOR_MONITOR_20270101","2027-01-01 00:00:00","2027-01-01 00:05:00");
        when(catalog.split(Family.SENSOR_MONITOR,from,to)).thenReturn(List.of(missing));
        var older=mock(Table.class);
        when(older.bare()).thenReturn("SENSOR_MONITOR_20261231");
        when(catalog.at(Family.SENSOR_MONITOR,from.minusDays(1))).thenReturn(Optional.of(older));
        assertThat(MonitorDays.parts(catalog,Fx.XINAN,from,to)).containsExactly(missing);
        assertThat(MonitorDays.parts(catalog,Fx.GJH,from,to)).containsExactly(missing,
                new Part(older,older.bare(),missing.from(),missing.to()));
    }
}

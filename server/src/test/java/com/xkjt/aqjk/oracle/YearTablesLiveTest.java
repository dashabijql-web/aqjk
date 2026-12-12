package com.xkjt.aqjk.oracle;

import static org.junit.jupiter.api.Assertions.assertTrue;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Db;
import com.xkjt.aqjk.config.DbSettings;

/** 只查表名单。提前核实次年建表进度，未建的不能当作新年已就绪。 */
@EnabledIfSystemProperty(named="aqjk.tables.year", matches="[0-9]{4}")
class YearTablesLiveTest {
    @Test void 元旦名单检查() {
        var props = new AqjkProperties("../../../项目交接-服务器及源码信息.md", Map.of(
                "xj", new Db("新疆库", null, null, null, "新疆联网（新疆库，aqjk 只读）", "XJLW"),
                "sg", new Db("陕甘库", null, null, null, "新疆联网（陕甘库，aqjk 只读）", "XKJT"),
                "tg", new Db("托管库", null, null, null, "托管矿井（aqjk 只读）", "MKTG")), List.of(), null, List.of());
        var at = LocalDate.of(Integer.parseInt(System.getProperty("aqjk.tables.year")),1,1).atStartOfDay();
        boolean ready=true;
        for (var c : new DbSettings(props).all().values()) {
            try (var db = new OracleDb(c,OracleProperties.defaults())) {
                db.refreshTables("元旦检查");
                assertTrue(db.tables().loaded());
                for (var family : TableCatalog.Family.values()) {
                    boolean before=db.tables().at(family,at.minusSeconds(1)).isPresent();
                    boolean after=db.tables().at(family,at).isPresent();
                    System.out.printf("CATALOG %s %s %s before=%s after=%s%n",c.key(),at.toLocalDate(),family,before,after);
                    ready &= before && after;
                }
            }
        }
        assertTrue(ready,"跨年前后的名单不全，检查建表和只读账号授权进度");
    }
}

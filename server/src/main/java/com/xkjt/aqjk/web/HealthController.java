package com.xkjt.aqjk.web;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.xkjt.aqjk.auth.scope.PublicEndpoint;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.DbSettings;

/** 看服务起没起来、是哪个版本（部署后检查用，不用登录）。不带库的地址和账号。 */
@RestController
public class HealthController {

    private final String version;
    private final OffsetDateTime startedAt = OffsetDateTime.now();
    private final List<String> dbs;
    private final int mines;

    public HealthController(ObjectProvider<BuildProperties> build, DbSettings dbSettings, AqjkProperties props) {
        BuildProperties b = build.getIfAvailable();
        this.version = b == null ? "dev" : b.getVersion() + " (" + b.getTime().atZone(ZoneId.systemDefault()).toLocalDateTime().withNano(0) + ")";
        this.dbs = List.copyOf(dbSettings.all().keySet());
        this.mines = props.mines() == null ? 0 : props.mines().size();
    }

    @PublicEndpoint
    @GetMapping("/api/health")
    public Map<String, Object> health() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", "UP");
        m.put("version", version);
        m.put("startedAt", startedAt.toString());
        m.put("dbs", dbs);
        m.put("mines", mines);
        return m;
    }
}

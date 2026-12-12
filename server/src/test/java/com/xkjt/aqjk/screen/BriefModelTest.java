package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static com.xkjt.aqjk.screen.BriefFactsTest.sample;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.json.JsonMapper;
import com.xkjt.aqjk.screen.BriefWriter.Menu;
import com.xkjt.aqjk.screen.BriefWriter.Point;
import com.xkjt.aqjk.screen.BriefWriter.Text;

class BriefModelTest {
    final JsonMapper json = JsonMapper.builder().build();
    final Menu menu = BriefWriter.prepare(List.of(sample("A",4,3),sample("B",8,10)));
    final List<String> received = new CopyOnWriteArrayList<>();
    HttpServer server;
    @AfterEach void stop() { if (server != null) server.stop(0); }

    BriefModel model(int status, IntFunction<String> reply) throws IOException {
        return endpoint(status, n -> json.writeValueAsString(Map.of("choices", List.of(Map.of("message", Map.of("content", reply.apply(n)))))));
    }

    BriefModel endpoint(int status, IntFunction<String> reply) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/chat", exchange -> {
            received.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = reply.apply(received.size()).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        server.start();
        return new BriefModel(json,"http://127.0.0.1:"+server.getAddress().getPort()+"/chat", "local");
    }

    @Test void 单矿零记录和全矿均有足够选项_不开模型只返回模板() throws Exception {
        var model = new BriefModel(json,"", "");
        for (var m : List.of(menu,BriefWriter.prepare(List.of(sample("甲",0,0))),BriefWriter.prepare(List.of(sample("天山俄矿",108,97))))) {
            var draft = model.compose(m);
            assertThat(draft.ai()).isFalse();
            assertThat(BriefWriter.check(m,draft.text())).isNull();
            assertThat(draft.text().size()).isBetween(220,350);
        }
        assertThatThrownBy(() -> new BriefModel(json,"https://example.org/chat", "a")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void 名称含禁词或过长时模板仍能生成并保留本矿跳转() {
        for (var code : List.of("安全", "测".repeat(70))) {
            var choices = BriefWriter.prepare(List.of(sample(code,0,0)));
            var text = BriefWriter.template(choices);
            assertThat(BriefWriter.check(choices,text)).isNull();
            assertThat(text.points()).allMatch(p -> p.mineCode().equals(code) && !p.text().contains(code));
        }
    }
    @Test void 空响应_缺少正文_截断标识均不得发布为模型简报() throws Exception {
        var valid = json.writeValueAsString(BriefWriter.template(menu));
        var draft = endpoint(200,n -> switch(n) {
            case 1 -> "";
            case 2 -> "{\"choices\":[{\"message\":{\"content\":null}}]}";
            default -> json.writeValueAsString(Map.of("choices",List.of(Map.of("finish_reason","length","message",Map.of("content",valid)))));
        }).compose(menu);
        assertThat(received).hasSize(3);
        assertThat(draft.ai()).isFalse();
        assertThat(BriefWriter.check(menu,draft.text())).isNull();
    }
    @Test void 超预算不截掉气体记录也不联网() throws Exception {
        var a = sample("A",1,0);
        var gas = new BriefFacts.Gas("A","A矿","s1","回风","甲烷","2026-12-12 08:02:00",null,
                1.5,1.0,"%",null,null,"未收有效结束",2,false,"核实".repeat(2100),"MINE");
        var row = new BriefFacts.MineDay(a.date(),a.code(),a.name(),a.db(),a.health(),a.alarms(),a.faults(),List.of(gas),List.of());
        var choices = BriefWriter.prepare(List.of(row));
        var draft = model(200,n -> "{}").compose(choices);
        assertThat(received).isEmpty();
        assertThat(draft.ai()).isFalse();
        assertThat(draft.text().points().get(0).text()).contains("1.5%");
        assertThat(choices.facts().gas()).containsExactly(gas);
    }
    @Test void 错矿_错点_数字对调_结论_超长全部拒绝() {
        var draft = BriefWriter.template(menu);
        var p = draft.points().get(0);
        for (var edited : List.of(new Point("A",p.sensorCode(),p.text()), new Point(p.mineCode(),"S",p.text()),
                new Point(p.mineCode(),"",p.text().replace("8次","4次")), new Point(p.mineCode(),"",p.text()+"安全无忧"))) {
            var points = new java.util.ArrayList<>(draft.points());
            points.set(0,edited);
            assertThat(BriefWriter.check(menu, new Text(draft.overview(),points,draft.attention()))).isNotNull();
        }
        assertThat(BriefWriter.check(menu, new Text("长".repeat(401),draft.points(),draft.attention()))).isNotNull();
    }
    @Test void 首轮错误回告模型重写_只发布通过的JSON() throws Exception {
        var valid = BriefWriter.template(menu);
        var draft = model(200, n -> n == 1 ? "{}" : json.writeValueAsString(valid)).compose(menu);
        assertThat(received).hasSize(2);
        assertThat(received.get(1)).contains("上次输出未通过", "0.1");
        assertThat(draft.ai()).isTrue();
        assertThat(draft.text()).isEqualTo(valid);
    }
    @Test void 两次重写后丢弃_不输出额外字段() throws Exception {
        String bad = json.writeValueAsString(BriefWriter.template(menu)).replaceFirst("\\{","{\"extra\":\"违规\",");
        var draft = model(200, n -> bad).compose(menu);
        assertThat(received).hasSize(3);
        assertThat(draft.ai()).isFalse();
        assertThat(draft.text().toString()).doesNotContain("违规");
    }
    @Test void 服务不可用交给调度器_不当格式错误立即重写() throws Exception {
        var offline = model(503,n -> "不可用");
        assertThatThrownBy(() -> offline.compose(menu)).isInstanceOf(IOException.class);
        assertThat(received).hasSize(1);
    }
    @Test void 气体峰值和矿名不能互换_原因中的文字不进入正文() {
        var a = sample("A",1,0);
        var gas = new BriefFacts.Gas("A","A矿","s1","回风","甲烷","2026-12-12 08:02:00",null,
                1.5,1.0,"%",null,null,"未收有效结束",2,false,"安全无忧","MINE");
        var row = new BriefFacts.MineDay(a.date(),a.code(),a.name(),a.db(),a.health(),a.alarms(),a.faults(),List.of(gas),List.of());
        var choices = BriefWriter.prepare(List.of(row,sample("B",4,1)));
        var valid = BriefWriter.template(choices);
        assertThat(valid.points().get(0).text()).contains("A矿","1.5%","未收有效结束").doesNotContain("安全无忧");
        var edited = new java.util.ArrayList<>(valid.points());
        edited.set(0, new Point("B","s1",edited.get(0).text().replace("A矿","B矿")));
        assertThat(BriefWriter.check(choices,new Text(valid.overview(),edited,valid.attention()))).isNotNull();
    }
}

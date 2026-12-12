package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import tools.jackson.databind.json.JsonMapper;

class BriefCheckTest {
    final JsonMapper json = JsonMapper.builder().build();
    final List<String> requests = new CopyOnWriteArrayList<>();
    final ByteArrayOutputStream output = new ByteArrayOutputStream();
    HttpServer server;
    final String[] args = {"brief-check","--synthetic"};
    int run(String endpoint, String... options) {
        return BriefCheck.run(options,endpoint,"demo-model",new PrintStream(output));
    }
    String endpoint(String body) throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/chat", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            var bytes=body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,bytes.length);
            try(var out=exchange.getResponseBody()) {out.write(bytes);}
        });
        server.start();
        return "http://127.0.0.1:"+server.getAddress().getPort()+"/chat";
    }
    @AfterEach void stop() { if (server!=null) server.stop(0); }

    @Test void 未明确选择合成样本和未配置时不发请求() throws Exception {
        var url=endpoint("{}");
        assertThat(run(url,"brief-check")).isEqualTo(2);
        assertThat(run(url,"brief-check","--synthetic","other")).isEqualTo(2);
        assertThat(run(null,args)).isEqualTo(2);
        assertThat(requests).isEmpty();
    }
    @Test void 合成十一矿一次请求_不输出正文和地址() throws Exception {
        var menu=BriefCheck.sample();
        var text=json.writeValueAsString(BriefWriter.template(menu));
        var url=endpoint(json.writeValueAsString(Map.of("choices",List.of(Map.of("message",Map.of("content",text))),
                "usage",Map.of("prompt_tokens",3030,"completion_tokens",320))));
        assertThat(run(url,args)).isZero();
        assertThat(requests).hasSize(1);
        var input=json.readTree(json.readTree(requests.get(0)).at("/messages/1/content").asString());
        assertThat(input.at("/facts/mines").asInt()).isEqualTo(11);
        assertThat(input.at("/facts/gas").size()).isEqualTo(5);
        assertThat(input.at("/facts/reviews").size()).isEqualTo(5);
        assertThat(output.toString()).contains("valid=true","promptTokens=3030","completionTokens=320").doesNotContain(url,"DEMO",text);
    }
    @Test void 格式失败不重写也不将模板记成通过() throws Exception {
        var url=endpoint("{\"usage\":{\"prompt_tokens\":\"private\"}}");
        assertThat(run(url,args)).isEqualTo(1);
        assertThat(requests).hasSize(1);
        assertThat(output.toString()).contains("valid=false","promptTokens=null").doesNotContain("private");
    }
}

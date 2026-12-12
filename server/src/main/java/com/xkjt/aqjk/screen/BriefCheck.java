package com.xkjt.aqjk.screen;

import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.stream.IntStream;

import tools.jackson.databind.json.JsonMapper;

/** 只验证一个已获准的简报接口。没有 Spring 上下文，不加载生产配置、矿名、数据库或发布任务。 */
public final class BriefCheck {
    private BriefCheck() {}

    static BriefWriter.Menu sample() {
        var health = new BriefFacts.Health("已载入", "已载入", "已载入", "2000-01-02 07:30:00");
        var rows = IntStream.rangeClosed(1,11).mapToObj(i -> {
            var code = "DEMO" + i;
            var name = "模拟" + i + "矿";
            var gas = new BriefFacts.Gas(code, name, code + "-G", "样例回风点", "甲烷", "2000-01-01 08:30:00",
                    "2000-01-01 08:32:00", 1.2, 1.0, "%", 120L, 2L, "已收结束", 1, false, "合成测试记录", "MINE");
            var review = new ReviewStore.Entry(code, code + "-T", "样例测点", "STABLE", "1999-12-31 20:00:00",
                    "2000-01-01 20:00:00", 24, "读数连续24小时未变");
            return new BriefFacts.MineDay("2000-01-01", code, name, "demo" + i%3, health,
                    List.of(i,i+1,2,3,4,3,2,3), List.of(1,1,2,1,2,1,2,1),
                    i <= 5 ? List.of(gas) : List.of(), i <= 5 ? List.of(review) : List.of());
        }).toList();
        return BriefWriter.prepare(rows);
    }

    public static int run(String[] args, String endpoint, String model, PrintStream out) {
        if (args.length != 2 || !"brief-check".equals(args[0]) || !"--synthetic".equals(args[1])
                || endpoint == null || endpoint.isBlank() || model == null || model.isBlank()) {
            out.println("未发送。使用 brief-check --synthetic，并设置 AQJK_CHECK_ENDPOINT 和 AQJK_CHECK_MODEL。");
            return 2;
        }
        try {
            var json = JsonMapper.builder().build();
            var client = new BriefModel(json,endpoint,model);
            var menu = sample();
            int size = json.writeValueAsBytes(menu).length;
            Long[] tokens = new Long[2];
            long started = System.nanoTime();
            var draft = client.checkOnce(menu,(input,output) -> { tokens[0] = input; tokens[1] = output; });
            long ms = (System.nanoTime()-started)/1_000_000;
            out.printf("synthetic=true valid=%s elapsedMs=%d menuBytes=%d promptTokens=%s completionTokens=%s%n",
                    draft.ai(), ms, size, tokens[0], tokens[1]);
            return draft.ai() ? 0 : 1;
        } catch (IllegalArgumentException e) {
            out.println("简报检查参数无效，请核对接口和模型名。");
            return 2;
        } catch (IOException e) {
            out.println("未取得可用响应，请核对接口、访问权限和超时。");
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.println("简报检查中断。");
            return 1;
        }
    }
}

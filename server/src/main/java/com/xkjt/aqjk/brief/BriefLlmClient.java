package com.xkjt.aqjk.brief;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.xkjt.aqjk.brief.BriefModels.BriefContent;
import com.xkjt.aqjk.brief.BriefModels.BriefFinding;
import com.xkjt.aqjk.brief.BriefModels.BriefWatchItem;
import com.xkjt.aqjk.brief.BriefModels.FactsPacket;
import com.xkjt.aqjk.brief.BriefValidator.ValidationResult;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * OpenAI 兼容内网大模型客户端（用于每日简报润色成文，temperature=0.1）。
 * 每次返回均经过 {@link BriefValidator} 四层防幻觉校验；未通过则将具体违规原因回传模型重算（最多重试 {@code llmMaxRetries} 次），
 * 仍失败或未配置接口地址时返回空，由调用方平滑降级为 {@link BriefTemplateWriter}。
 */
@Component
public class BriefLlmClient {

    private static final Logger log = LoggerFactory.getLogger(BriefLlmClient.class);

    private static final String SYSTEM_PROMPT = """
            你是徐矿集团煤矿安全监控中心简报撰写助手。请严格依据提供的 JSON 事实数据包撰写每日安全简报：
            1. 严禁编造任何未在 JSON 中出现的数字、矿名或测点；所有数字必须与 JSON 完全一致；
            2. 气体峰值必须与其所属矿名出现在同一句中；如 fanDualStops 非空，必须在标题、总览和重点事项中明确写出主扇/局扇同停情况；
            3. 严禁出现禁词：事故、违规、瞒报、造假、遮挡、无需处置、安全无忧、绝对安全、完全正常、无风险；
            4. 标题 ≤ 35 字，总字数 220～350 字（绝对不超过 400 字），重点条目 1～4 条（每条 ≤ 75 字），关注项 1～2 条；
            5. 仅输出 JSON 对象，字段：headline, overview, findings[{mine,mineName,sensor,title,detail,severity,jumpTarget}], watchItems[{mine,mineName,sensor,text}]。
            """;

    private final BriefProperties props;
    private final JsonMapper json;
    private final HttpClient http;

    public BriefLlmClient(BriefProperties props, JsonMapper json) {
        this.props = props;
        this.json = json;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(10, props.llmTimeoutSeconds())))
                .build();
    }

    /** 可替换的底层调用接口（便于单元测试直接注入假模型响应验证重试与防幻觉拦截）。 */
    @FunctionalInterface
    interface CompletionCall {
        String complete(String systemPrompt, String userPrompt) throws Exception;
    }

    public Optional<BriefContent> generateValidated(FactsPacket facts) {
        if (!props.llmConfigured()) return Optional.empty();
        return generateValidated(facts, this::callHttp);
    }

    Optional<BriefContent> generateValidated(FactsPacket facts, CompletionCall call) {
        String factsJson = json.writeValueAsString(facts);
        String userPrompt = "事实数据包：\n" + factsJson;
        int maxAttempts = 1 + Math.max(0, props.llmMaxRetries());

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                String raw = call.complete(SYSTEM_PROMPT, userPrompt);
                BriefContent candidate = parseCandidate(facts, raw);
                ValidationResult vr = BriefValidator.validate(facts, candidate);
                if (vr.valid()) {
                    return Optional.of(candidate);
                }
                log.warn("简报模型第 {} 次输出未通过防幻觉校验：{}", attempt, vr.violations());
                userPrompt = "上次输出未通过安全校验，请修复以下问题并仅输出合规 JSON：\n"
                        + String.join("\n", vr.violations())
                        + "\n\n原始事实数据包：\n" + factsJson;
            } catch (Exception e) {
                log.warn("简报模型第 {} 次调用失败：{}", attempt, e.toString());
            }
        }
        return Optional.empty();
    }

    private String callHttp(String sys, String user) throws Exception {
        String base = props.llmBaseUrl().endsWith("/") ? props.llmBaseUrl().substring(0, props.llmBaseUrl().length() - 1) : props.llmBaseUrl();
        URI uri = URI.create(base + "/chat/completions");
        Map<String, Object> body = Map.of(
                "model", props.llmModel(),
                "temperature", 0.1,
                "messages", List.of(
                        Map.of("role", "system", "content", sys),
                        Map.of("role", "user", "content", user)));
        HttpRequest.Builder req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(props.llmTimeoutSeconds()))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (props.llmApiKey() != null && !props.llmApiKey().isBlank()) {
            req.header("Authorization", "Bearer " + props.llmApiKey());
        }
        HttpResponse<String> resp = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("LLM HTTP " + resp.statusCode());
        }
        JsonNode root = json.readTree(resp.body());
        return root.path("choices").path(0).path("message").path("content").asText("");
    }

    private BriefContent parseCandidate(FactsPacket facts, String raw) {
        String cleaned = stripCodeFence(raw);
        JsonNode node = json.readTree(cleaned);
        String headline = node.path("headline").asText("");
        String overview = node.path("overview").asText("");
        List<BriefFinding> findings = new java.util.ArrayList<>();
        for (JsonNode fn : node.path("findings")) {
            findings.add(new BriefFinding(
                    textOrNull(fn, "mine"), textOrNull(fn, "mineName"), textOrNull(fn, "sensor"),
                    fn.path("title").asText(""), fn.path("detail").asText(""),
                    fn.path("severity").asText("MEDIUM"), fn.path("jumpTarget").asText("mine")));
        }
        List<BriefWatchItem> watch = new java.util.ArrayList<>();
        for (JsonNode wn : node.path("watchItems")) {
            watch.add(new BriefWatchItem(textOrNull(wn, "mine"), textOrNull(wn, "mineName"),
                    textOrNull(wn, "sensor"), wn.path("text").asText("")));
        }
        String dataNote = facts.missingMines() != null && !facts.missingMines().isEmpty()
                ? "注：统计期间" + String.join("、", facts.missingMines()) + "数据存在缺失，已按实际收到记录汇总。"
                : (facts.dbHealthNote() == null ? "三库数据采集正常，已自动合并短时反复报警并过滤单台风机正常切换。" : facts.dbHealthNote());
        String plain = BriefTemplateWriter.buildPlainText(headline, overview, findings, watch, dataNote, BriefTemplateWriter.ATTRIBUTION_AI);
        return new BriefContent(facts.reportDate(), headline, overview, List.copyOf(findings), List.copyOf(watch),
                dataNote, plain, true, BriefTemplateWriter.ATTRIBUTION_AI, props.llmModel(),
                facts.missingMines() == null ? List.of() : List.copyOf(facts.missingMines()));
    }

    private static String stripCodeFence(String s) {
        if (s == null) return "{}";
        String t = s.trim();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n');
            if (nl > 0) t = t.substring(nl + 1);
            if (t.endsWith("```")) t = t.substring(0, t.length() - 3);
        }
        return t.trim();
    }

    private static String textOrNull(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || v.isNull()) return null;
        String s = v.asText();
        return s.isBlank() ? null : s;
    }
}

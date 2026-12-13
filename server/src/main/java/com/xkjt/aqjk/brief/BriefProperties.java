package com.xkjt.aqjk.brief;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * E 每日安全简报配置（{@code aqjk.brief.*}）。
 * 内网大模型接口（E0）未配置时自动降级为确定性模板直出，保证每日 07:30 稳定产出。
 */
@ConfigurationProperties(prefix = "aqjk.brief")
public record BriefProperties(
        @DefaultValue("true") boolean enabled,
        /** OpenAI 兼容接口地址，例如 http://10.x.x.x:8000/v1；留空表示暂不调模型，直接模板成文。 */
        @DefaultValue("") String llmBaseUrl,
        @DefaultValue("") String llmApiKey,
        @DefaultValue("qwen2.5-32b-instruct") String llmModel,
        @DefaultValue("30") int llmTimeoutSeconds,
        @DefaultValue("2") int llmMaxRetries) {

    public boolean llmConfigured() {
        return llmBaseUrl != null && !llmBaseUrl.isBlank();
    }

    public static BriefProperties defaults() {
        return new BriefProperties(true, "", "", "qwen2.5-32b-instruct", 30, 2);
    }
}

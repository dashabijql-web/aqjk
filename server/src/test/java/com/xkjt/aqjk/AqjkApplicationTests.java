package com.xkjt.aqjk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.screen.DetectProperties;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AqjkApplicationTests {

    @Autowired MockMvc mvc;
    @Autowired AqjkProperties props;
    @Autowired DetectProperties detect;

    @Test
    void 首页是打进jar的页面且每次确认() throws Exception {
        // MockMvc 不跟着转发走：/ 只断言转到 index.html，内容看 /index.html（真服务上用 curl 看过 / 本身）
        mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("index.html"));
        // 静态 html 的响应头不带 charset（浏览器按页面里的 <meta charset="UTF-8">），这里按 UTF-8 读
        String html = mvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-cache")))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("徐矿集团安全监控智能管理平台");
    }

    @Test
    void 平台判报警的设置_配置文件里的和测试用的默认值一样() {
        assertThat(detect).isEqualTo(DetectProperties.defaults());
        assertThat(detect.mineEndSlack()).containsOnlyKeys("652201028630");
        assertThat(props.mines()).anyMatch(m -> m.code().equals("652201028630") && m.name().equals("哈密能源"));
    }

    @Test
    void 带哈希的assets长期缓存() throws Exception {
        Resource[] js = new PathMatchingResourcePatternResolver().getResources("classpath:/static/assets/index-*.js");
        assertThat(js).as("static/assets 里应有打包好的 index-*.js").isNotEmpty();
        mvc.perform(get("/assets/" + js[0].getFilename()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.allOf(
                        Matchers.containsString("max-age=31536000"), Matchers.containsString("immutable"))));
    }

    @Test
    void jar里只有这一次打包的页面文件() throws IOException {
        // 旧的打包文件留在 jar 里会被当成公开文件给出去（12-10：A1a 拆包前的入口里有首页和演示数据）
        var r = new PathMatchingResourcePatternResolver();
        assertThat(r.getResources("classpath:/static/assets/index-*.js")).as("公开入口只能有一个").hasSize(1);
        assertThat(r.getResources("classpath:/static/assets/app/Home-*.js")).as("首页那一包只能有一个").hasSize(1);
    }

    @Test
    void 健康检查不带库的地址() throws Exception {
        mvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.dbs").value(Matchers.contains("xj", "sg", "tg")))
                .andExpect(jsonPath("$.mines").value(11))
                .andExpect(content().string(Matchers.not(Matchers.containsString("jdbc"))));
    }

    @Test
    void 规则按默认配置绑定() throws IOException {
        AqjkProperties.Rules r = props.rules();
        assertThat(r.methaneTypes()).containsExactly("0001", "0011", "0043");
        assertThat(r.methaneTypesByMine()).containsEntry("141026014453", List.of("0044"));
        assertThat(r.coTypes()).containsExactly("0004");
        assertThat(r.pipeExcludeWords()).containsExactly("管道", "管路", "埋管");
        assertThat(r.localFan().sensorType()).isEqualTo("1004");
        assertThat(r.localFan().includeWords()).contains("局部通风", "局扇", "主扇", "备扇", "主风机", "备风机");
        assertThat(r.localFan().excludeWords()).containsExactly("压风机");
        assertThat(r.onlineWindowMinutes()).isEqualTo(30);
        assertThat(r.o2Types()).containsExactly("0012");
        assertThat(r.tempTypes()).containsExactly("0003");
        assertThat(r.tempExcludeWords()).containsExactly("电机");
        assertThat(r.localFanTypes()).containsExactly("1001");
        assertThat(r.mainFanTypes()).containsExactly("1010");
        assertThat(r.onoffExcludeWords()).containsExactly("馈电", "风筒", "调试");
        assertThat(r.mineOfflineMinutes()).isEqualTo(10);
        assertThat(props.mines()).hasSize(11)
                .anySatisfy(m -> {
                    assertThat(m.name()).isEqualTo("张双楼");
                    assertThat(m.region()).isEqualTo("xz");
                    assertThat(m.db()).isEqualTo("sg");
                });
    }
}

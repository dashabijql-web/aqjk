package com.xkjt.aqjk.screen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static com.xkjt.aqjk.screen.BriefFactsTest.*;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import com.xkjt.aqjk.local.LocalDb;

class BriefJobTest {
    private final Instant start = Instant.parse("2026-12-12T23:30:00Z");
    private final ScreenCache cache = mock(ScreenCache.class);
    private final BriefCollector collector = mock(BriefCollector.class);
    private final BriefModel model = mock(BriefModel.class);
    @TempDir Path dir;
    @Test void 北京时间七点半开始_持久化重试_重启不重复发_第四次失败模板() throws Exception {
        when(collector.codes()).thenReturn(Set.of("A"));
        when(collector.collect(eq(DAY),anyList(),any())).thenReturn(List.of(sample("A",3,2)));
        when(model.compose(any())).thenThrow(new IOException());
        assertThat(BriefJob.latest(start.minusSeconds(1))).isEqualTo(DAY.minusDays(1));
        for (int n=0; n<=3; n++) try (var local = LocalDb.open(dir.resolve("brief.db"))) {
            var store = new BriefStore(local, JsonMapper.builder().build());
            var job = new BriefJob(cache, collector, store, model, CollectProperties.defaults());
            Instant at = start.plusSeconds(n*900L);
            job.run(at.minusSeconds(1));
            verify(model,times(n)).compose(any());
            job.run(at);
            job.run(at.plusSeconds(1));
            verify(model,times(n+1)).compose(any());
            var state = store.state(DAY);
            assertThat(state.modelAttempts()).isEqualTo(n+1);
            if (n<3) {
                assertThat(state.published()).isNull();
                assertThat(state.next()).isEqualTo(at.plusSeconds(900).toEpochMilli());
            } else {
                assertThat(state.draft()).contains("\"ai\":false");
                job.run(at.plusSeconds(900));
                verify(model,times(4)).compose(any());
            }
            job.stop();
        }
    }
    @Test void 缺矿先重试_部分发布不用模型_补齐后才完成() throws Exception {
        var a = sample("A",2,2);
        var b = sample("B",3,2);
        when(collector.codes()).thenReturn(Set.of("A","B"));
        when(collector.collect(eq(DAY),anyList(),any())).thenReturn(List.of(a));
        try (var local = LocalDb.open(dir.resolve("partial.db"))) {
            var store = new BriefStore(local, JsonMapper.builder().build());
            var job = new BriefJob(cache, collector, store, model, CollectProperties.defaults());
            for (int i=0; i<4; i++) job.run(start.plusSeconds(900L*i));
            verifyNoInteractions(model);
            assertThat(store.state(DAY).published()).isNotNull();
            assertThat(store.state(DAY).draft()).isNull();
            var published = store.state(DAY).published();
            job.run(start.plusSeconds(3600));
            assertThat(store.state(DAY).published()).isEqualTo(published);
            when(collector.collect(eq(DAY),anyList(),any())).thenReturn(List.of(a,b));
            when(model.compose(any())).thenThrow(new IOException()).thenReturn(
                    new BriefModel.Draft(BriefWriter.template(BriefWriter.prepare(List.of(a,b))),true));
            job.run(start.plusSeconds(4500));
            assertThat(store.state(DAY).published()).isEqualTo(published);
            assertThat(store.state(DAY).publishedCodes()).containsExactly("A");
            job.run(start.plusSeconds(5400));
            verify(model,times(2)).compose(any());
            assertThat(store.state(DAY).publishedCodes()).containsExactlyInAnyOrder("A","B");
            assertThat(store.state(DAY).published()).isEqualTo(start.plusSeconds(5400).toEpochMilli());
            assertThat(store.state(DAY).draft()).contains("\"ai\":true");
            job.stop();
        }
    }
}

package com.xkjt.aqjk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.xkjt.aqjk.local.LocalDb;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.web.authentication.session.SessionAuthenticationException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.session.SessionInformation;

class LoginPlacesTest {
    final AtomicLong clock = new AtomicLong(System.currentTimeMillis());
    final LoginPlaces places = new LoginPlaces(clock::get,null);
    final AqjkUser user = new AqjkUser(2,"viewer","测试",Role.VIEWER,false,Set.of(),1,2,false,true,true,true);

    @Test void 满60秒优先_其余按登录先后_销毁后释放名额() {
        places.registerNewSession("one",user);
        places.registerNewSession("two",user);
        // 测试时推进时钟，再用一次正常刷新模拟仍在轮询的一处。
        clock.addAndGet(60_000);
        places.refreshLastRequest("one");
        places.registerNewSession("three",user);
        assertThat(places.getSessionInformation("two").isExpired()).isTrue();
        places.removeSessionInformation("two");
        places.removeSessionInformation("three");
        places.registerNewSession("four",user);
        assertThat(places.getAllSessions(user,true)).extracting(SessionInformation::getSessionId).containsExactlyInAnyOrder("one","four");
    }

    @Test void 并行登记不能越过个人上限_不同账号各算各的() {
        IntStream.range(0,16).parallel().forEach(i -> places.registerNewSession("v"+i,user));
        assertThat(places.getAllSessions(user,false)).hasSize(2);
        var all = new AqjkUser(1,"shared","测试",Role.OPERATOR,true,Set.of(),1,20,true,true,true,true);
        for (int i=0;i<21;i++) places.registerNewSession("a"+i,all);
        assertThat(places.getAllSessions(all,false)).hasSize(20);
        assertThat(places.getSessionInformation("a0").isExpired()).isTrue();
        assertThat(places.getAllSessions(user,false)).hasSize(2);
    }

    @Test void 释放多个名额写入失败时全部保留_恢复后一次释放(@TempDir Path dir) {
        try (var db = LocalDb.open(dir.resolve("test.db"))) {
            var tokens = new RememberMeTokens(db);
            var registry = new LoginPlaces(clock::get,tokens);
            var reduced = new AqjkUser(2,"viewer","测试",Role.VIEWER,false,Set.of(),1,1,false,true,true,true);
            for (var id : java.util.List.of("one","two")) {
                registry.registerNewSession(id,user);
                tokens.create(id,user.username(),"test",null,clock.get());
                assertThat(registry.remember(id,id,user)).isTrue();
            }
            db.jdbc().execute("CREATE TEMP TRIGGER reject_write BEFORE DELETE ON persistent_logins "
                    + "WHEN OLD.series='two' BEGIN SELECT RAISE(ABORT,'test'); END");
            assertThatThrownBy(() -> registry.registerNewSession("three",reduced))
                    .isInstanceOf(SessionAuthenticationException.class).hasMessage("暂时无法释放登录名额");
            assertThat(registry.getSessionInformation("three")).isNull();
            assertThat(registry.getAllSessions(user,false)).hasSize(2);
            assertThat(tokens.countUser(user.username())).isEqualTo(2);
            db.jdbc().execute("DROP TRIGGER reject_write");
            registry.registerNewSession("three",reduced);
            assertThat(registry.getAllSessions(user,false)).extracting(SessionInformation::getSessionId).containsExactly("three");
            assertThat(tokens.countUser(user.username())).isZero();
        }
    }
}

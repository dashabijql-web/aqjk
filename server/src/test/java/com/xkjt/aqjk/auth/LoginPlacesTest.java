package com.xkjt.aqjk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.session.SessionInformation;

class LoginPlacesTest {
    final AtomicLong clock = new AtomicLong(System.currentTimeMillis());
    final LoginPlaces places = new LoginPlaces(clock::get);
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
}

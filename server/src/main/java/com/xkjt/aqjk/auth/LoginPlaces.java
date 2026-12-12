package com.xkjt.aqjk.auth;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistryImpl;

/** 单实例的登录名额。请求时间只用于判断哪一处已长时间没有请求，同组按登记顺序选择。 */
final class LoginPlaces extends SessionRegistryImpl {
    private record Place(long order, long last) {}
    private final Map<String,Place> places = new HashMap<>();
    private final LongSupplier now;
    private long sequence;

    LoginPlaces(LongSupplier now) { this.now = now; }

    @Override public synchronized void registerNewSession(String id, Object principal) {
        super.registerNewSession(id,principal);
        long at = now.getAsLong();
        places.put(id,new Place(++sequence,at));
        int limit = principal instanceof AqjkUser u ? u.maxSessions() : 1;
        var active = getAllSessions(principal,false);
        if (active.size() <= limit) return;
        long cutoff = at-60_000;
        active.stream().filter(s -> !s.getSessionId().equals(id))
                .sorted(Comparator.comparing((SessionInformation s) -> places.get(s.getSessionId()).last()>cutoff)
                        .thenComparingLong(s -> places.get(s.getSessionId()).order()))
                .limit(active.size()-limit).forEach(SessionInformation::expireNow);
    }

    @Override public synchronized void removeSessionInformation(String id) {
        places.remove(id);
        super.removeSessionInformation(id);
    }

    @Override public synchronized void refreshLastRequest(String id) {
        super.refreshLastRequest(id);
        places.computeIfPresent(id,(key,place) -> new Place(place.order(),now.getAsLong()));
    }
}

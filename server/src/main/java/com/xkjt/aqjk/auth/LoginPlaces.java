package com.xkjt.aqjk.auth;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.web.authentication.session.SessionAuthenticationException;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.core.session.SessionRegistryImpl;

/** 单实例的登录名额。请求时间只用于判断哪一处已长时间没有请求，同组按登记顺序选择。 */
final class LoginPlaces extends SessionRegistryImpl {
    private record Place(long order, long last) {}
    private final Map<String,Place> places = new HashMap<>();
    private final LongSupplier now;
    private long sequence;
    private final Map<String,String> remembered = new HashMap<>();

    SessionAuthenticationStrategy strategy(RememberMeTokens tokens) {
        var rotate = new ChangeSessionIdAuthenticationStrategy();
        return (auth,request,response) -> {
            rotate.onAuthentication(auth,request,response);
            String id = request.getSession().getId();
            String series = (String) request.getAttribute(AqjkRememberMeServices.VERIFIED);
            synchronized (this) {
                if (series != null) {
                    var current = tokens.get(series);
                    if (current == null || !auth.getName().equals(current.username()))
                        throw new SessionAuthenticationException("该设备的自动登录已失效");
                }
                register(id,auth.getPrincipal(),series);
            }
        };
    }

    synchronized boolean remember(String id, String series, AqjkUser user) {
        var info = getSessionInformation(id);
        if (info == null || info.isExpired() || !user.equals(info.getPrincipal())) return false;
        remembered.put(id,series);
        return true;
    }

    LoginPlaces(LongSupplier now) { this.now = now; }

    @Override public synchronized void registerNewSession(String id, Object principal) {
        register(id,principal,null);
    }

    private void register(String id, Object principal, String series) {
        if (series != null) {
            for (var prior : getAllSessions(principal,false)) {
                if (series.equals(remembered.get(prior.getSessionId()))) {
                    prior.expireNow();
                    remembered.remove(prior.getSessionId());
                }
            }
        }
        super.registerNewSession(id,principal);
        if (series != null) remembered.put(id,series);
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
        remembered.remove(id);
        places.remove(id);
        super.removeSessionInformation(id);
    }

    @Override public synchronized void refreshLastRequest(String id) {
        super.refreshLastRequest(id);
        places.computeIfPresent(id,(key,place) -> new Place(place.order(),now.getAsLong()));
    }
}

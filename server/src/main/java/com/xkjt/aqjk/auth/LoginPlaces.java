package com.xkjt.aqjk.auth;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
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
    private final RememberMeTokens tokens;
    private long sequence;
    private final Map<String,String> remembered = new HashMap<>();

    SessionAuthenticationStrategy strategy() {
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

    LoginPlaces(LongSupplier now, RememberMeTokens tokens) {
        this.now = now;
        this.tokens = tokens;
    }

    @Override public synchronized void registerNewSession(String id, Object principal) {
        register(id,principal,null);
    }

    private void register(String id, Object principal, String series) {
        long at = now.getAsLong();
        long cutoff = at-60_000;
        int limit = principal instanceof AqjkUser u ? u.maxSessions() : 1;
        var active = getAllSessions(principal,false);
        var replaced = active.stream().filter(s -> series != null && series.equals(remembered.get(s.getSessionId()))).toList();
        active.removeAll(replaced);
        active.removeIf(s -> id.equals(s.getSessionId()));
        var victims = active.stream()
                .sorted(Comparator.comparing((SessionInformation s) -> places.get(s.getSessionId()).last()>cutoff)
                        .thenComparingLong(s -> places.get(s.getSessionId()).order()))
                .limit(Math.max(0,active.size()+1-limit)).toList();
        var devices = victims.stream().map(s -> remembered.get(s.getSessionId())).filter(Objects::nonNull).toList();
        // 先用一条语句撤销全部被释放设备的自动登录。写失败时不改变已有名额。
        if (!devices.isEmpty()) {
            try { tokens.deleteDevices(devices); }
            catch (RuntimeException ex) {
                var failure = new SessionAuthenticationException("暂时无法释放登录名额");
                failure.initCause(ex);
                throw failure;
            }
        }
        for (var old : java.util.stream.Stream.concat(replaced.stream(),victims.stream()).toList()) {
            remembered.remove(old.getSessionId());
            old.expireNow();
        }
        super.registerNewSession(id,principal);
        if (series != null) remembered.put(id,series);
        places.put(id,new Place(++sequence,at));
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

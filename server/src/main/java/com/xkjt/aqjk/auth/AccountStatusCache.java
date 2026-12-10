package com.xkjt.aqjk.auth;

import java.util.concurrent.ConcurrentHashMap;

/**
 * 账号状态（启用没有、token_version、到期时间）的内存缓存，给 {@link SessionGuardFilter} 每个请求查用。
 * 每个账号最多 statusCacheSeconds（10）秒查一次库。
 * 单独做成 bean（而不是让过滤器自己当 bean）：过滤器是 bean 的话，Spring Boot 会把它再挂到 Servlet 容器上一次（第十轮 1-2）。
 */
public class AccountStatusCache {

    private record Cached(UserRepo.Status status, long at) {}

    private final UserRepo users;
    private final long cacheMs;
    private final ConcurrentHashMap<Long, Cached> cache = new ConcurrentHashMap<>();

    public AccountStatusCache(UserRepo users, AuthProperties p) {
        this.users = users;
        this.cacheMs = p.statusCacheSeconds() * 1000L;
    }

    /** 账号没了返回 null。 */
    public UserRepo.Status get(long id, long now) {
        Cached c = cache.get(id);
        // >=：缓存 0 秒（测试）时每次都查库；用 > 的话同一毫秒里的第二个请求还拿旧状态（12-10 测试偶发失败查出）
        if (c == null || now - c.at() >= cacheMs) {
            c = new Cached(users.status(id), now);
            cache.put(id, c);
        }
        return c.status();
    }

    /** 同一进程里改了账号（网页上改密）后马上生效，不用等 10 秒；命令行是另一个进程，靠缓存到期。 */
    public void evict(long userId) {
        cache.remove(userId);
    }
}

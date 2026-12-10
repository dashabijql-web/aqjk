# 第十轮 Gemini 评审（2026-12-10 下午，审登录和权限代码）

提示词：`评审-第十轮-提问.md`。Claude 的核对、事先的看法、逐条对照、用户的决定见文末。

## Gemini 回复原文

（用户 12-10 14:40 前后贴回；读文件、跑命令的 "Analyzed / Ran ..." 几十行省略：读了提问、第八轮存档、计划、`server/` 和 `web/` 里登录相关的全部代码和测试，并反编译查了 Spring Security 7.2.0 / Spring Boot 4.2.0 / sqlite-jdbc 3.53.4.0 的相关类。原文里的 `file:///…` 链接只留文件名和行号）

以下基于对 `server/`、`web/` 源码以及本地依赖 **Spring Security 7.2.0 / Spring Boot 4.2.0 / sqlite-jdbc 3.53.4.0** 字节码的实际核查，按 9 问逐项给出评审结论（只读，未修改任何文件）。

---

### 1. 能不能绕过登录、越权看数据

**结论：核心认证拦截（`/api/**`、`voice/**`、`/assets/app/**`、CSRF、会话固定）整体扎实，但存在 1 个高危静态缓存边界漏洞（`assets/app/` 带 `public, immutable` 缓存头）和 2 个安全加固缺陷（`SessionGuardFilter` 二次注册、启动自检漏检非 `/api/` 路径与反向 `PUBLIC_API`）。**

- **高 · WebConfig.java:20-22 · 登录后才给的 `/assets/app/**` 下发了 `Cache-Control: max-age=31536000, public, immutable`**
  - **依据**：核对 7.2.0 `CacheControlHeadersWriter.writeHeaders()`，响应里只要已有 `Cache-Control` 头，它就直接 `return` 不覆盖。`/assets/app/**` 命中 `WebConfig` 的 `/assets/**`，因此带着 `public, immutable, max-age=31536000` 返回。
  - **问题**：公用电脑（矿上值班机）退出登录后，浏览器磁盘缓存里仍长期保留含首页与全部演示数据的 `Home-*.js`，`immutable` 使其不再向后端校验；若未来前置内网代理，`public` 允许共享缓存直接发给未登录用户。
  - **怎么复现**：登录后抓包 `GET /assets/app/Home-*.js`，可见 `Cache-Control: max-age=31536000, public, immutable`；退出登录后在同一浏览器新开标签直接访问该 URL 或离线重放，不经过后端鉴权即返回完整脚本。
  - **怎么改**：在 WebConfig.java 中于 `/assets/**` 之前单独加 `/assets/app/**` 映射，设为 `CacheControl.noCache().cachePrivate()`（每次必须经后端鉴权：未登录回 401，已登录命中 304 不重传，且禁止共享缓存）。

- **中 · SecurityConfig.java:85-88, 141 · `SessionGuardFilter` 声明为 `@Bean`，被 Spring Boot 自动二次注册为外层 Servlet 过滤器**
  - **依据**：`SessionGuardFilter` 继承 `OncePerRequestFilter`，声明为 `@Bean` 后，Spring Boot 4.2 会自动将其注册进 Tomcat 过滤器链（默认 `Ordered.LOWEST_PRECEDENCE`，在 `springSecurityFilterChain`（`-100`）之后）。目前因 `OncePerRequestFilter` 在首轮打标记而恰好跳过二次执行，但一旦后续加 `@Order` 或改分发类型极易在安全链之外误执行。
  - **怎么复现**：启动服务检查 Tomcat 注册的 `Filter` 列表，`sessionGuardFilter` 同时出现在 `SecurityFilterChain` 内部与 Servlet 容器顶层。
  - **怎么改**：为 `SessionGuardFilter` 加一个 `FilterRegistrationBean<SessionGuardFilter>` 并 `setEnabled(false)`（或把状态缓存抽成独立普通 Bean 供 `AuthController` 调 `evict()`，在 `securityFilterChain()` 里直接 `new SessionGuardFilter(...)`）。

- **中 · ApiAnnotationCheck.java:37-43 · 启动自检漏掉非 `/api/` 路径，且未反向校验 `SecurityConfig.PUBLIC_API`**
  - **问题**：① 第 37 行 `if (!path.startsWith("/api/")) continue;`——以后谁写了个 `@GetMapping("/export/alarms")` 忘加 `/api/`，自检直接放行，任何已登录用户（含单矿账号）都能调；② 第 41 行只查 `@PublicEndpoint → PUBLIC_API`，不查反向（若 `PUBLIC_API` 误加了业务路径或通配符如 `/api/auth/**`，自检不报错）。
  - **怎么复现**：新增无注解的 `@GetMapping("/screen")` 或往 `PUBLIC_API` 加 `"/api/auth/state"`，服务照常启动。
  - **怎么改**：扫描所有 `com.xkjt.aqjk` 包下 Controller 的全部路径（不再按 `/api/` 过滤），并强制 `PUBLIC_API` 与 `@PublicEndpoint` 集合完全一致且禁止含 `*` 通配符。

- **说明（核验无问题项）**：
  - `csrf.spa().csrfTokenRepository(csrfRepo)`：经查 7.2.0 `CsrfConfigurer` 字节码，`.spa()` 设置 `SpaCsrfTokenRequestHandler`，后续 `.csrfTokenRepository(csrfRepo)` 仅替换仓库，不会丢掉 SPA 处理器，CSRF 生效。
  - `sessionFixation(f -> f.changeSessionId())` + `requestCache.disable()`：登录前不建会话、登录后新建或换 ID，无会话固定漏洞。
  - `/error`：Boot 4.2 `ErrorProperties` 默认 `includeStacktrace / includeMessage / includeBindingErrors` 均为 `NEVER`，不泄堆栈和异常信息（仅直接访问 `/error` 会出 Whitelabel 默认页，属极低风险）。

---

### 2. 记住我

**结论：4 处改造方向全对，但存在 2 个高危缺陷（并发续签竞争触发假盗用、不勾记住我重登不清旧 Cookie 致跨号越权）和 2 个中危问题（先换令牌发 Cookie 再做账号状态检查、令牌明文落库进每日备份）；"连续 7 天没用才失效"实现基本正确，仅有一处极窄边界。**

- **高 · AqjkRememberMeServices.java:78-94 + RememberMeTokens.java:39-42 · 并发请求同时用当前令牌续签时互相覆盖，误报 `REMEMBER_ME_THEFT` 把领导踢回登录页**
  - **问题**：`processAutoLoginCookie` 读库和 `rotate` 既无按 `series` 加锁，SQL 也没有 `WHERE series = ? AND token = ?` 原子条件。同一浏览器在后端重启或 30 分钟空闲到期瞬间发出 2 个并发请求（如双标签页同时轮询，或刷新并发拉资源），线程 A 和 B 同时读到旧 `T1`，A 写成 `(token=T2, prev=T1)` 并发 `Set-Cookie: T2`，B 覆盖写成 `(token=T3, prev=T1)` 并发 `Set-Cookie: T3`。若 A 的响应后到达浏览器，浏览器存下 `T2`，而库里只有 `T3` 和 `T1`——下次续签直接命中 `else` 报 `REMEMBER_ME_THEFT` 并作废该电脑免登！
  - **怎么复现**：同一有效 `aqjk-remember` Cookie，无 `JSESSIONID` 并发发 2 个 `GET /api/auth/state`（例如用 `CountDownLatch` 同步到达），拿第一个返回的新 Cookie 再请求一次，即触发 401 + `REMEMBER_ME_THEFT`。
  - **怎么改**：在 `AqjkRememberMeServices` 中按 `series` 分段加锁（或在 `RememberMeTokens` 内使用事务 + `UPDATE ... WHERE series = ? AND token = ?`，影响行数为 0 时重查一次走 15 秒 `prev_token` 宽限分支），确保同一次轮换只产生唯一新 `token`。

- **高 · AqjkRememberMeServices.java:64-72 · 未覆盖 `loginSuccess()`：公用浏览器不勾记住我重登时残留前人 Cookie，超时后静默切回前人账号**
  - **依据**：核对 7.2.0 `AbstractRememberMeServices.loginSuccess()`，`rememberMeRequested()` 为 `false` 时直接 `return`，既不调 `onLoginSuccess()` 也不清浏览器里已有的记住我 Cookie；即使勾了记住我重登，`onLoginSuccess()` 也没删请求里自带的旧 `series`（库里留 7 天孤儿行）。
  - **怎么复现**：账号 A（全矿）勾选记住我登录（未成功点退出或会话被清）→ 同一浏览器直接提交账号 B（单矿）且**不勾**记住我登录 → 30 分钟空闲后 `IdleTimeoutFilter` 作废 B 的会话，`RememberMeAuthenticationFilter` 用残留的 A 的 Cookie 把 B 静默升级登录为 A。
  - **怎么改**：重写 `loginSuccess()`：无论本次是否勾选 `remember-me`，只要请求带着旧 `aqjk-remember` Cookie，一律先从 SQLite 删掉旧 `series`；未勾选时再调 `cancelCookie(request, response)`。

- **中 · AqjkRememberMeServices.java:89-108 · 先轮换令牌写库并发新 Cookie，最后才由父类检查停用/到期/密码到期**
  - **依据**：核对 7.2.0 `AbstractRememberMeServices.autoLogin()`，`processAutoLoginCookie()` 返回后父类才执行 `userDetailsChecker.check(user)`；抛出 `AccountStatusException`（停用、`expires_at` 到期、90 天 `PWD_EXPIRED`）时，父类只调 `cancelCookie()` 而不删库记录。
  - **问题**：当个人账号满 90 天密码到期或 `expires_at` 到期时，第 91 行已把 `persistent_logins` 轮换并续期 7 天，第 107 行先发了一条带新有效令牌的 `Set-Cookie`，父类随后追加第二条 `Max-Age=0` 的 `Set-Cookie`，且 SQLite 里那条令牌永远没被删。
  - **怎么复现**：把测试账号 `pwd_changed_at` 改为 100 天前，带记住我 Cookie 访问 `/api/auth/state`：响应中出现两条 `Set-Cookie: aqjk-remember=...`（第一条是新令牌、第二条删 Cookie），且库里 `persistent_logins` 行仍在并更新了 `last_used`。
  - **怎么改**：在 `processAutoLoginCookie()` 里**先** `loadUserByUsername()` 检查角色及 `isEnabled() / isAccountNonExpired() / isCredentialsNonExpired()`，不合格直接 `tokens.delete(series)` 并抛 `RememberMeAuthenticationException`，全部通过后再 `rotate` 和 `setCookie`。

- **中 · RememberMeTokens.java:26-42 + AqjkRememberMeServices.java:89, 92 · 令牌明文存 SQLite（且随每日备份留 30 天）**
  - **问题**：`persistent_logins` 的 `token` / `prev_token` 明文存库，且 DailyJobs.java:127 的 `VACUUM INTO` 会原样打包进 `data/backup/aqjk-*.db`。任何人读到库或备份文件即可直接拼 Cookie 免密登录，且比对用的 `String.equals` 非常量时间。
  - **怎么复现**：直接查 `SELECT series, token FROM persistent_logins` 即可拼出 `Base64(series + ":" + token)` 登录。
  - **怎么改**：`token` / `prev_token` 在入库前做 SHA-256（Hex/Base64），比对时对客户端令牌做 SHA-256 后用 `MessageDigest.isEqual` 常量时间比对（宽限期要重发新 Cookie 的问题：宽限期内无法从哈希还原新明文令牌，因此宽限期要么只认证不重发新 Cookie——客户端第一个成功响应已拿到新 Cookie；要么在内存短缓存 `series -> newToken` 15 秒）。

- **说明（关于"连续 7 天没用才失效"、后端重启、被挤下线、改密、停用）**：
  - **连续 7 天没用**：正常大屏只要夜间有超过 30 分钟的空闲，就会触发续签刷新 `last_used` 和 7 天 Cookie 有效期，符合预期。唯一极窄边界：若 24 小时值班台连续 7 天每 <30 分钟都有人点鼠标（会话从未断开），`RememberMeAuthenticationFilter` 7 天内一次都不会跑，第 8 天突然重启服务时会发现 `aqjk-remember` 已过期（属低风险边界，可接受）。
  - **后端重启**：`SecurityConfig:96-98` 每次随机 `key` 仅用于同 JVM 内 `RememberMeAuthenticationProvider` 验签，不影响跨重启 SQLite 令牌恢复，写法正确。
  - **被挤下线**：经查 7.2.0 `RememberMeConfigurer.init()` 与 `SessionManagementConfigurer.createConcurrencyFilter()`、`CompositeLogoutHandler`，`ConcurrentSessionFilter` 确已挂上 `AqjkRememberMeServices` 作为 `LogoutHandler`，被挤下线会只删本机 `series`（但见第 3 题：如果该机离线时被挤掉则不会触发清理，下次打开会复活反挤别人）。
  - **改密 / 停用**：CLI 和 `AuthController` 均调用了 `tokens.deleteUser(name)`，但未与 `UPDATE sys_user` 放同一事务（见第 7 题）。

---

### 3. 空闲超时和会话

**结论：过滤器顺序（`ConcurrentSessionFilter` → `IdleTimeoutFilter` → `RememberMeAuthenticationFilter` → `SessionGuardFilter`）设计合理、轮询排除基本生效，但在实际并发和浏览器刷新场景下有 4 个必须处理的问题：刷新白屏吐 JSON、`IdleTimeoutFilter` 并发 500、10 秒轮询导致并发踢人变"随机踢在线大屏"、以及双标签页记住我续签占双倍名额。**

- **高 · AuthJson.java:152-158 + SessionGuardFilter.java:76-91 · 被挤下线或账号变动后按 F5 刷新（`GET /`），浏览器直接显示裸 JSON 白屏**
  - **问题**：`ConcurrentSessionFilter`（调 `json::kicked`）和 `SessionGuardFilter`（调 `json.accountChanged`）都没有区分请求是 `/api/**` 还是页面入口 `GET /`（或 `index.html`），一律直接写 `401 application/json` 并中断过滤链。
  - **怎么复现**：登录大屏 → 在别处挤掉该会话（或 CLI 执行 `user kick`）→ 在大屏浏览器按 F5 刷新页面 → 整个浏览器窗口显示纯文本 `{"code":"KICKED_OUT","message":"账号已在其他位置登录，请重新登录"}`，需再按一次 F5 才出登录页。
  - **怎么改**：在 `kicked()` 和 `SessionGuardFilter` 的 `changed` 分支判断请求路径：对页面导航（如 `/`、`/index.html` 或非 `/api/`、`/assets/app/`、`/voice/` 且 `Accept` 含 `text/html`）清理会话后重定向 `/?reason=kicked` / `/?reason=changed`（或直接放行让其返回 `index.html`）；仅对 `/api/**`、`/assets/app/**`、`/voice/**` 返回 401 JSON。同时在 `kicked()` 返回前调用 `csrfRepo.saveToken(csrfRepo.generateToken(req), req, res)`（与 `logoutSuccess` 第 129 行保持一致，因为 `ConcurrentSessionFilter` 的 `CsrfLogoutHandler` 刚把 `XSRF-TOKEN` 删掉了）。

- **中 · IdleTimeoutFilter.java:40-50 · 并发请求遇到 30 分钟超时时，第 40 行 `s.getAttribute()` 抛未捕获 `IllegalStateException` 变 HTTP 500**
  - **问题**：只有第 47 行 `s.invalidate()` 包在 `try/catch (IllegalStateException)` 里，第 40 行 `s.getAttribute(AuthJson.LAST_ACTIVE)` 没有包。30 分钟刚过瞬间，若同一浏览器两个并发请求到达，线程 A 先执行 `s.invalidate()`，线程 B 在第 40 行立刻抛 `IllegalStateException` 返回 500。
  - **怎么复现**：两个并发请求在 `now - last > idleMs` 时刻携带同一 `JSESSIONID` 到达即可触发。
  - **怎么改**：把读取 `s.getAttribute(AuthJson.LAST_ACTIVE)` 一起包进 `try/catch (IllegalStateException)`，捕获后 `holder.clearContext()` 并标记 `IDLE_EXPIRED` 放行。

- **中 · SecurityConfig.java:128-132 · 10 秒轮询破坏"挤掉最早登录"语义，满 20 处时随机踢掉在线大屏（可能误踢领导并删其记住我）**
  - **依据**：核对 7.2.0 `ConcurrentSessionFilter.doFilter()`（每次请求都调 `sessionRegistry.refreshLastRequest()`）与 `ConcurrentSessionControlAuthenticationStrategy.allowableSessionsExceeded()`（按 `SessionInformation.getLastRequest()` 升序挑最早的 `expireNow()`）。
  - **问题**：所有在线大屏每 10 秒轮询一次，全部把 `lastRequest` 刷新在最近 0～10 秒内。当通用账号 `xkjt` 达到 20 处、第 21 人登录时，会踢掉"碰巧 9.8 秒前刚轮询完"的那台在线大屏——哪怕那是刚登录的领导电脑——且踢掉时还会连带把领导的记住我令牌永久删掉。
  - **怎么复现**：账号 A（`max_sessions=2`）登录 S1、S2，让 S1 在第 9 秒轮询一次、S2 不轮询，再登 S3：被踢的是晚登录的 S2 而非 S1；当全部在轮询时踢人目标取决于 10 秒轮询相位，近乎随机。
  - **怎么改**：短期（A1b）保持 `xkjt` `max_sessions=20`（若演示人数可能接近 20 可先调到 30，并在 `ConcurrentSessionControlAuthenticationStrategy` 或自定义 `SessionRegistry` 中，对超过 60 秒无请求的已关闭浏览器优先淘汰，仍全部在线时按会话**创建时间**而非 10 秒轮询时间淘汰，避免随机误踢刚开屏的领导）。

- **中 · AqjkRememberMeServices.java:75-109 + `RememberMeAuthenticationFilter` · 同机双标签页并发记住我续签产生"幽灵会话"，误踢另一台合法电脑**
  - **依据**：核对 7.2.0 `RememberMeAuthenticationFilter.doFilter()`，每次自动登录都会调用 `sessionStrategy.onAuthentication()` → `RegisterSessionAuthenticationStrategy` 新建并注册一个 `HttpSession`。
  - **问题**：个人账号（`max_sessions=2`）在电脑 1 开 2 个标签页、电脑 2 开 1 个标签页。电脑 1 满 30 分钟空闲（或服务重启）瞬间，2 个标签页同时带记住我 Cookie 发起轮询：即使修了令牌竞争，两个请求因为都没带有效 `JSESSIONID`，会各自创建一个新 `HttpSession`（`S_A`、`S_B`）注册进 `SessionRegistry`，瞬间占 3 处配额把**电脑 2 挤下线**，且浏览器只保留最后一个 `JSESSIONID`，另一条变成滞留 30 分钟的幽灵会话。
  - **怎么复现**：`max_sessions=2` 账号登电脑 1（勾记住我）、电脑 2；令电脑 1 的 `JSESSIONID` 失效后并发发 2 个带电脑 1 记住我 Cookie 的请求，再去请求电脑 2 的会话即收到 `401 KICKED_OUT`。
  - **怎么改**：在 `Session` 或 `SessionRegistry` 旁记录 `series -> sessionId`（或在自定义 `ConcurrentSessionControlAuthenticationStrategy` 里：同一 `series` 续签时只替换该 `series` 先前的会话，不计入跨设备名额）。

- **低 · SessionGuardFilter.java:34, 107-110 · `GET /api/health` 算作"在用"、离线被挤后记住我可复活**
  - **问题**：① `isActivity()` 对除 `POLLING` 外所有 `/api/` 都刷新 `LAST_ACTIVE`，若监控探针或页面带着 Cookie 调 `GET /api/health` 会续命；② 某台机器关闭浏览器期间若被挤掉，`ConcurrentSessionFilter` 没机会跑它的 `logout()`，其 `persistent_logins` 仍有效，下次打开会静默复活并反挤掉正在用的人（因 `persistent_logins` 未关联 `sessionId`）。
  - **怎么改**：① 把 `GET /api/health` 加入排除清单（或仅对需登录的业务接口更新 `LAST_ACTIVE`，排除 `PUBLIC_API`）；② `persistent_logins` 增加可空列 `last_session_id`（或在内存 `Map<sessionId, series>` 映射），被 `allowableSessionsExceeded` 踢掉的会话顺带删掉其对应 `series`（可在 P1/P2 处理）。
  - **核验确认**：超时后由记住我静默续签时，经 7.2.0 `RememberMeConfigurer.configure()` 和 `RememberMeAuthenticationFilter.doFilter()` 字节码确认，确实依次执行了 `ConcurrentSessionControl`、`ChangeSessionId`、`RegisterSession`、`CsrfAuthenticationStrategy`，且 `SessionGuardFilter` 正确写入了 `LAST_ACTIVE`、记录了 `REMEMBER_ME_LOGIN` 并补发了 `XSRF-TOKEN`；仅当 10～20 台大屏全天挂机时每 30 分钟记 2 条审计（日均 1000～2000 条），需注意第 7 题里 `cli audit` 的默认 50 条容易被刷屏。

---

### 4. 锁定和密码

**结论：账号不存在时的恒定耗时（假 BCrypt）和统一提示做得很好；但锁定存在 2 个高危缺陷（单 IP 并发请求在 BCrypt 窗口内绕过 5 次限制并直接打爆全局 20 次锁、`user unlock` 解不了全局锁），改密接口 `/api/auth/password` 漏检账号过期及审计，另有 2 个中低边界问题。**

- **高 · LoginAuthenticator.java:42-54 + LoginGuard.java:47-69 · 单台电脑并发 20 个错密码可直接绕过单 IP 5 次锁，故意全局锁死通用账号 `xkjt`**
  - **问题**：`lockedSeconds()` 在 BCrypt(12)（约 200～350ms）之前查，而 `onFailure()` 在 BCrypt 之后写库，且 `onFailure()` 本身不在事务内。攻击者只需在**单台电脑（同一 IP）**同时并发发 20 个错误密码请求（对 `/api/auth/login` 或 `/api/auth/password` 均可）：20 个请求全部通过 `lockedSeconds == 0`，随后陆续算完 BCrypt 全部调用 `onFailure()` 写入 20 条失败记录，直接触发 `recent >= 20` 全局锁，把所有领导电脑上的 `xkjt` 登录通道锁死 15 分钟！同时还把单 IP 5 次限流放大成并发暴力破解窗口，且 `fails` 置 0 后并发尾请求会再把它加回 `1`。
  - **怎么复现**：单机用 20 个线程同时 `POST /api/auth/login`（带有效 CSRF、错误密码、`username=xkjt`），全部返回前已往 `sys_login_attempt` 插入 20 行并触发 `ACCOUNT_LOCKED`，换另一 IP 用正确密码登录 `xkjt` 被 `401 LOCKED` 拒绝。
  - **怎么改**：① 对同一 `(username, ip)` 在内存加并发互斥/限流（如 `ConcurrentHashMap<String, Semaphore>` 限制同一 `(username, ip)` 最多 1 个在途认证请求，或进入时先悲观占位，超过立刻拒绝），同时把 `LoginGuard.onFailure()` 放进 `db.tx()` 单事务并判断 `locked_until > now` 时不再追加计入全局失败数；② 顺手明确：全局 20 次锁设计本身也允许拥有 4 个内网 IP 的人（4×5=20）在 15 分钟内故意锁死 `xkjt`，A1b 期间至少要封住单 IP 并发这一条直通车。

- **高 · LoginGuard.java:83-85 · `user unlock` 不清 `sys_login_attempt`，全局锁解锁形同虚设**
  - **问题**：`unlock(username)` 只删了 `sys_login_lock`，没清理或标记 `sys_login_attempt` 里最近 15 分钟的失败记录。管理员执行 `user unlock xkjt` 解开全局锁后，任意一台电脑哪怕只输错 **1 次**密码，`onFailure()` 查 `COUNT(*) FROM sys_login_attempt WHERE username = ? AND ok = 0 AND at > now - 15m` 立刻 ≥ 20，当场再次全局锁死 15 分钟！
  - **怎么复现**：触发 `xkjt` 全局锁（20 次）→ 执行 `user unlock xkjt` → 任意 IP 输错 1 次密码 → 立刻再次 `ACCOUNT_LOCKED` 锁 15 分钟。
  - **怎么改**：`unlock(username)` 在同一事务里同时执行 `DELETE FROM sys_login_lock WHERE username = ?` 和 `DELETE FROM sys_login_attempt WHERE username = ? AND ok = 0`（或记一条 `unlocked_at` 时间戳，统计全局失败时加条件 `at > unlocked_at`）。

- **中 · AuthController.java:80-111 · 未登录改密接口 `/api/auth/password` 存在 4 处疏漏**
  - **问题**：
    1. **漏检账号到期**（第 98～100 行）：检查了 `enabled`、`webLogin`、`allowSelfPwd`，漏了 `if (a.expired(now))`——已到期账号虽不能登录，却能通过该接口改密码、清 `must_change_pwd`、删记住我并记 `PASSWORD_CHANGED`；
    2. **未截断超长 `username`**（第 84 行）：`LoginAuthenticator:37` 截断到 64 字符，这里没截断，可被写入超大字符串撑大 `sys_login_attempt` / `sys_login_lock` / `sys_audit_log`；
    3. **拒绝分支漏写审计**（第 88、98～100 行）：`LOCKED`、`DISABLED`、`CLI_ONLY`、`NOT_ALLOWED` 均未记审计（`LoginAuthenticator` 都记了）；
    4. **未立刻驱逐缓存 & 非单事务**（第 106～107 行）：没调 `sessionGuardFilter.evict(a.id())`（同进程旧会话最多还会活 10 秒），且 `users.setPassword` 与 `tokens.deleteUser` 不在同一事务。
  - **怎么复现**：给测试账号设置已过去的 `expires_at`，调用 `POST /api/auth/password` 返回 `200 {"ok":true}`。
  - **怎么改**：补 `if (name.length() > 64) name = name.substring(0, 64);`、补 `if (a.expired(now)) return fail(403, "EXPIRED", ...)`、补全拒绝分支审计、把改密与清记住我包入 `db.tx()` 并调用 `evict(a.id())`。
  - **补充说明**：`/api/auth/password` 免登录本身**没问题**（因它要求原密码并走同一套 BCrypt + `LoginGuard` + CSRF，只偷到会话或记住我 Cookie 但不知道原密码的人无法改密）。另确认历史 3 次语义：`UserRepo.setPassword` + `AuthController:101-104` 检查的是 `[当前密码, 前1次, 前2次]` 共 3 个哈希（含当前密码，管理员重置后也防改回旧密码），实现自洽。

- **低 · LoginGuard.java:88-92 · 未满 5 次的 `fails` 永不衰减也不清理**
  - **问题**：`prune()` 只删 `locked_until < now AND fails = 0`，`sys_login_lock` 无 `updated_at`。用户某天输错 4 次没再登，几个月后再错 1 次立刻锁 15 分钟。
  - **怎么改**：`sys_login_lock` 增 `updated_at` 列（Schema V2），超过 `lockMinutes`（如 15 分钟）无失败时把 `fails` 归零并允许 `prune()` 清理。

- **低 · Passwords.java:79 · 空格和控制字符被算作"符号"类**
  - **问题**：`!Character.isLetterOrDigit(c)` 会把空格 `' '`、`\t`、不可见控制字符算成符号类（例如 `"Abcdefgh 1"` 算 4 类全满，且首尾空格容易造成用户输错密码）。
  - **怎么改**：明确禁止控制字符与首尾空格，符号类限制为可见非字母数字字符（`!Character.isLetterOrDigit(c) && !Character.isWhitespace(c) && !Character.isISOControl(c)`）。

---

### 5. 按矿过滤的骨架

**结论：骨架思路正确（`AuthorizedMines` 包级私有构造 + `MineAccessGuard` + 5 注解 + 启动自检），但单靠现有自检还防不住"标了 `@RequireMineScope` 却忘了调 `MineAccessGuard`"和"漏加 `/api/` 前缀"两条路子；另外 `MineAccessGuard.require` 有一处空指针 Bug。**

- **中 · RequireMineScope.java:19 + ApiAnnotationCheck.java:30-49 · 标了 `@RequireMineScope` 但方法体忘了过滤，启动自检查不出来**
  - **问题**：`@RequireMineScope` 仅做 `@PreAuthorize("hasAnyRole('VIEWER', 'OPERATOR')")`。如果以后开发者在 `/api/screen` 或新接口上标了 `@RequireMineScope`，却忘了注入 `AqjkUser` 或忘了调 `MineAccessGuard.resolve()`，直接返回全量内存快照，`ApiAnnotationCheck` 会完全通过，导致单矿账号看到全集团 11 矿数据。
  - **怎么复现**：写一个 `@RequireMineScope @GetMapping("/api/leak") public Object leak() { return allMinesData; }`，启动完全正常。
  - **怎么改**：在 A2 加 ArchUnit 之前即可加强两步：① 为 `AuthorizedMines` 写一个 `HandlerMethodArgumentResolver`（对不接收矿筛选参数的接口直接由框架从当前用户签发 `AuthorizedMines` 注入 Controller）；② `ApiAnnotationCheck` 强制检查：凡标 `@RequireMineScope` 的方法，参数列表里必须包含 `AuthorizedMines` 或 `@AuthenticationPrincipal AqjkUser`，否则启动直接失败。

- **中 · MineAccessGuard.java:65-67 · `require(user, null)` 抛出 `NullPointerException`（HTTP 500）**
  - **问题**：`return resolve(user, List.of(mineCode));` 在 `mineCode == null` 时 `List.of(null)` 直接抛 NPE 变成 500，而不是 403 `MineAccessDeniedException`。另外 `resolve` 遇到 `?mine=`（空串）会触发 403 + 越权审计（业务上若前端误传空串需留意）。
  - **怎么复现**：单元测试调用 `guard.require(user, null)` 立即抛 `NullPointerException`。
  - **怎么改**：`if (mineCode == null || mineCode.isBlank()) throw new MineAccessDeniedException(...);` 再调 `resolve(user, List.of(mineCode))`。

- **A4 照 ScopeProbeController.java 写 `/api/screen` 时必须注意的代码级要点**：
  1. **绝不把全量快照对象直接暴露给 Controller**：仿照 `AuthorizedMines` 编译期防线，把采集快照封装在包内私有或只暴露 `ScreenProjectionService.project(AuthorizedMines am)`（全矿 `ALL` 走预构建成品 DTO，非 `ALL` 一律实时重算，严禁把 `FullScreenSnapshot` 注入 Controller）。
  2. **重算全部衍生汇总，禁止只滤 `mines` 数组**：`kpi`、`regions`（只留有授权矿的片区且只加授权矿，防同片区减法反推）、`sensorKinds`（先滤矿再重算片区和全集团）、`alarms`（**必须先 `am.contains(a.mineCode())` 过滤，再截已结束前 40 条**）、`trend24h`（按 `mineCode` 分桶存近 48h，按 `am.codes()` 相加）。若对投影结果做缓存，Key 必须包含 `(snapshotVersion, am.codes())`，绝不能按 `role` / `region` / `db` 缓存。
  3. **路径与轮询清单严格对齐**：`/api/screen` 路径须精确匹配 `SessionGuardFilter.POLLING` 的 `"GET /api/screen"`（不要改成 `/api/screen/all` 或带尾斜杠，否则每 10 秒轮询会被算成"在用"、彻底破坏 30 分钟空闲超时）；以后新增单矿页轮询接口（如 `/api/mines/{code}/live`）也必须同步加入 `POLLING`（或支持 `PathPattern` 匹配）。
  4. **片区参数与单矿隔离**：若接口接收 `?region=`，须先展开为矿编码列表再交 `MineAccessGuard.resolve()`，交集为空直接 403 记审计，不静默返空；第三阶段单矿页上线后，按第八轮设计在 `/api/screen` 拒绝单矿账号（`!user.allMines() && am.codes().size() <= 1`）。
  5. **防 `@RestControllerAdvice` 吞掉 403**：若 A4 新增全局 `@ExceptionHandler(Exception.class)`，必须显式重新抛出 `AccessDeniedException` 与 `AuthenticationException`，否则会截胡 `@PreAuthorize` 异常并把 403 变成 500。
  6. **测试兜底**：按第八轮第 3 题，对单矿/片区账号调 `/api/screen` 拿到的原始 JSON 字符串做全文断言，确认**不出现任何未授权矿的 12 位编码、简称、全称**（重点同库跨矿：新安 vs 张双楼）。

---

### 6. 前端

**结论：整体状态机清晰，CSRF 重试和多标签页 `BroadcastChannel` 均无死循环；但有 1 个高危联动 Bug（`auth.me()` 把 401 当断网 `Offline`）、3 个中危状态/体验 Bug（`onActivity` 断网后 5 分钟不重试、`doLogout` 竞态与静默吞错、`Home` 异步包失败恢复仍留白屏）以及若干清理/拆包细节。**

- **高 · auth.js:36-40 + App.vue:77-96 · `auth.me()` 把 401 当成 `Offline`（服务断连），导致假断网 10 秒、吞掉踢人原因、登录失败**
  - **问题**：当会话处于 `KICKED_OUT` 或 `ACCOUNT_CHANGED` 时，`GET /api/auth/me` 会被后端 `ConcurrentSessionFilter` / `SessionGuardFilter` 拦截返回 **401**。但 `auth.me()` 见 `!res.ok` 就抛 `Offline`！导致：① `boot()` 在 `phase === 'boot'` 时误报"连不上服务器，稍后自动重试"并吞掉真实原因；② 在 `phase === 'home'`（如多标签页收到 `login` 广播调用 `boot()`）时甚至**不会退回登录页**；③ `post('login')` 在无 `XSRF-TOKEN` 或 403 CSRF 重取时先调 `await me()`，也会因 401 抛 `Offline` 导致用户明明服务器在线却报"连不上服务器，请稍后再试"。
  - **怎么复现**：被挤掉后（`JSESSIONID` 仍留着、未访问过其它接口），直接调 `GET /api/auth/me` 或由另一标签触发 `boot()` → 界面显示橙色"连不上服务器，稍后自动重试" 10 秒。
  - **怎么改**：后端按第 3 题修复的同时，在 auth.js:36-40 的 `me()` 里显式处理 `res.status === 401`：解析 `{ code }` 返回 `{ authenticated: false, reason: body.code || 'UNAUTHORIZED' }`；在 App.vue:72-76 中若 `!m.authenticated && m.reason`，直接 `backToLogin(m.reason)`。

- **中 · App.vue:152-161 · `onActivity()` 报"在用"失败后 5 分钟内不再重试，导致正常操作的用户被误踢超时**
  - **问题**：第 155 行在发 `auth.touch()` 之前就把 `lastTouch = now` 写死了，但第 159 行 `.catch(() => {})` 注释写着"网断了：下次动的时候再报"。若第 26 分钟网络抖动或重启瞬间 `touch()` 失败，`lastTouch` 已更新，后续 5 分钟内再怎么动鼠标键盘都不会补发 `touch()`，到第 30 分钟直接被后端踢下线。另外，若测试/配置把 `idleTimeout` 调得小于等于 `touchSeconds`（如自测用 3 分钟空闲而 `touchSeconds` 仍是 300 秒），正常操作也会被踢。
  - **怎么复现**：在 dev 把 `idle-timeout` 设 6m，第 5 分钟断网动鼠标触发 `touch` 失败，1 秒后恢复网络继续动鼠标，观察 Network 面板 5 分钟内无任何 `touch` 请求，第 6 分钟被退回登录页。
  - **怎么改**：只在 `auth.touch()` 成功（且未抛异常）时才把 `lastTouch = Date.now()`；失败时仅加短冷却（如 10 秒防刷屏）；同时把节流间隔取 `Math.min(cfg.touchSeconds || 300, Math.floor((cfg.idleTimeoutSeconds || 1800) / 3))`。

- **中 · App.vue:130-134 + auth.js:75-81 · `doLogout()` 未等后端完成就切回登录页、且网络失败静默吞错**
  - **问题**：① 先 `backToLogin('')` 再 `await auth.logout()`：若退出请求较慢、用户在登录页立刻重新登录，后返回的退出响应会删掉刚建立的新会话和 CSRF Cookie；② 若退出时断网，`auth.logout()` 吞掉异常直接回登录页，而服务器会话和浏览器 `aqjk-remember` Cookie 均未清掉，公用电脑连上网刷新又会自动回到已登录态；③ 广播 `{ type: 'logout' }` 在 `await` 之后，慢网时其他标签页的报警声音不能立刻停。
  - **怎么改**：点击退出立刻 `stopSpeak()` + 广播 `{ type: 'logout' }`，先 `await auth.logout()`（返回是否成功）再 `backToLogin()`；若 `logout()` 因断网失败，在登录页给明确橙色警告（"退出请求未送达服务器，公用电脑请联网后重试或关闭浏览器"）。

- **中 · App.vue:23-30, 67-76 · `Home` 异步包加载失败后，若 `boot()` 发现已登录（如记住我续签或网络恢复），仍留永久空白屏**
  - **问题**：`defineAsyncComponent` 重试 2 次仍失败后调用 `fail()`，组件永久进入失败态（无 `errorComponent`，渲染为空），随后调 `boot()`。若此时 `auth.me()` 返回 `authenticated: true`（例如 3 秒网络抖动恢复，或记住我刚自动续签），第 69 行 `phase.value = 'home'` 因原本就是 `'home'`，Vue **不会重新挂载 `<Home>`**，页面永久黑屏！
  - **怎么复现**：登录后在 DevTools 把 `assets/app/Home-*.js` 设为 Block 3 秒后解除拦截，2 次重试结束后 `boot()` 返回 `authenticated: true`，界面停在纯底色空白屏。
  - **怎么改**：给 `<Home :key="homeKey" ... />` 加 `homeKey`，在 `onError` 的 `fail()` 之前或 `boot()` 确认 `authenticated: true` 且从错误恢复时递增 `homeKey`，强制重新挂载拉取。

- **中 · Home.vue:129-140 + LoginView.vue:258-262 · 未清理的 `setTimeout` 导致组件卸载后误切状态**
  - **问题**：① `Home.vue:133` 的 `MOCK_FIRE_AT.forEach((s) => setTimeout(load, ...))` 在 `onBeforeUnmount` 中未清理且未把 `lost = true`——用户点退出后，若定时器到期仍会调 `state()` 拿到 401 并触发 `onLost('UNAUTHORIZED')`，把登录页闪成橙色"请重新登录"并广播；② `LoginView.vue:261` 的 `setTimeout(() => emit('done'), 450)` 在 `onBeforeUnmount` 未清理，450ms 内若被另一标签页踢出，到期仍会发 `done` 把 `phase` 误切回 `'home'`。
  - **怎么改**：两处均保存 timer id 并在 `onBeforeUnmount` 中 `clearTimeout`；`Home.vue` 卸载时置 `lost = true`。

- **低 · vite.config.js:7-26, 39-41 · 拆包检查范围与公开入口实测**
  - **实测结果**：已检查打包产物 index-BD5X_mCc.js，确实**不含任何演示数据或真实测点名称**；但因 `LoginView` 引了 `config/mines.js`，公开包里含 11 座矿的 12 位国标编码和矿名（仅用于画背景地图等高点位，如合规要求极严可改为纯经纬度数组）。
  - **盲区**：① `PRIVATE` 只列了 `/src/mock/`、`/src/Home.vue`、`/src/layouts/`，没覆盖 `/src/api/index.js` 和业务组件目录；② `rolldownOptions.output` 只设了 `chunkFileNames: 'assets/app/...'`，未设 `assetFileNames` 且插件跳过了非 chunk 文件，导致 `Home-*.css` / `MapStage3D-*.css` 落在公开的 `assets/` 下（目前纯样式无数据，但以后 CSS 若嵌业务资源会被公开）。
  - **怎么改**：`PRIVATE` 补上 `/src/api/index.js` 及明确的非登录页组件；另顺手把 api/index.js:17-28 里的网络错误/5xx 统一转为 `Offline`（供 A4 接真数据时 `Home.vue` 正确显示"和服务器的连接中断"），以及 LoginView.vue:214, 251 锁定账号比较补 `.toLowerCase()` 与后端一致。

---

### 7. 本机 SQLite 和命令行

**结论：SQLite WAL + 单连接 + `PRAGMA user_version` 事务建表整体干净（经查 `sqlite-jdbc 3.53.4.0` 字节码，4 个 pragma 属性名全部正确生效）；但存在 4 个实用/安全隐患：CLI 在错误工作目录运行会误建空库、账号改动与删记住我不在同一事务、`DailyJobs` 归档未设只读且未防 CSV 公式注入、以及 Windows Server 2012 R2 下的权限/DLL/编码坑。**

- **中 · Cli.java:94-95, 367 · 相对路径按 `user.dir` 解析，管理员在默认目录跑命令会在 `C:\Windows\System32\data\` 静默新建空库**
  - **问题**：在 Windows Server 2012 R2 上"以管理员身份运行 CMD"默认工作目录是 `C:\Windows\System32`。若管理员敲 `java -jar D:\aqjk\aqjk.jar user passwd xkjt`，`Cli.Config.load()` 找不到 `config/application.yml`，`LocalDb.open(Path.of("data/aqjk.db"))` 会直接在 `System32` 下建 `data\aqjk.db` 并报错"没有这个账号"。
  - **怎么复现**：在任意不含 `config/` 的目录执行 `java -jar .../aqjk.jar user list`，观察当前目录被自动创建了 `data/aqjk.db`。
  - **怎么改**：未传 `--db` 且当前目录无 `config/application.yml` 时，优先回退到 jar 所在目录（`Cli.class.getProtectionDomain().getCodeSource().getLocation()`）；并且除 `init-accounts` 外，`user` / `audit` 子命令发现目标 `.db` 文件不存在时直接拒绝启动、提示切到服务目录或传 `--db`，绝不自动建空库。

- **中 · Cli.java:180-225, 239-245, 117, 132-134 · 事务分裂、允许建通用管理员、配置硬编码、未记 OS 操作人**
  - **问题**：
    1. `scope / passwd / disable / kick` 里修改 `sys_user` 与 `tokens.deleteUser(name)` 分在两个独立语句里（非单事务）；因 `persistent_logins` 未存 `token_version`，若删记住我一步失败，被踢/改范围/改密的用户仍可凭记住我续签拿回新会话；
    2. `user create admin2 --role=ADMIN --generic` 没有被拒绝，会建出一个 `allow_self_pwd=0, max_sessions=20` 的通用管理员；
    3. `Cli.defaults()` 硬编码了 `passwordHistory=3 / passwordMaxAgeDays=90` 等，不读 `config/application.yml` 中的 `aqjk.auth.*`；
    4. 所有 CLI 操作的 `actor` 都是笼统的 `"CLI_LOCAL"`，不记录当前 Windows 登录用户名（`System.getProperty("user.name")`），不利于运维追责；
    5. `audit` 命令无条数上限且不支持按 `--level` / `--event` 筛选，20 台大屏挂机每天产生上千条 `SESSION_TIMEOUT` + `REMEMBER_ME_LOGIN`，默认查最近 50 条只覆盖约 30 分钟，会把 `LOGIN_FAIL` / `USER_*` / `ACCESS_DENIED` 淹没。
  - **怎么改**：把账号变更和 `tokens.deleteUser()` 包入 `c.db.tx()`；禁止 `!role.business() && generic`；从 `application.yml` 读取 `aqjk.auth.*`；`actor` 改为 `"CLI_LOCAL:" + System.getProperty("user.name", "?")`；P2 为 `audit` 加 `--level=` / `--event=` 过滤。

- **中 · DailyJobs.java:89-120, 123-137 · 审计归档非原子写、未设只读、CSV 漏 `\r` 且未防 Excel 公式注入、失败未入审计**
  - **问题**：① 直接写 `.csv.gz`，写半截崩溃会留坏文件；② 未把归档文件设为只读（违背第八轮"只读压缩 CSV"设计）；③ `csv()` 漏了 `\r`，且归档专门带 BOM 给 Excel 打开，但 `username`/`uri`/`detail` 未防 `= + - @` 开头的 Excel 公式注入（如登录尝试传入 `username = "=cmd|..."` 会原样进审计表和 CSV）；④ 归档或备份失败只写 logback 普通日志，未记 `HIGH` 级审计事件。
  - **怎么改**：先写 `.tmp` 再 `Files.move(..., ATOMIC_MOVE)`，完成后调用 `f.toFile().setReadOnly()`；`csv()` 增加 `\r` 判断，并对 `= + - @ \t \r` 开头字段前置单引号 `'`；在 `catch` 里记录 `AUDIT_ARCHIVE_FAIL` / `DB_BACKUP_FAIL`（`Level.HIGH`）。
  - **关于审计触发器**：`LocalSchema.java:106-111` 的 `audit_no_update` / `audit_no_early_delete` 对应用层有效，但无法阻止任何拥有 `aqjk.db` 写权限的本机人员 `DROP TRIGGER` 或覆盖文件，因此必须依赖下面的 NTFS 权限加固。

- **中 · Windows Server 2012 R2 部署与运行必踩的 4 个注意事项（A1b 部署清单必查）**：
  1. **服务账号与 NTFS 权限（最关键）**：不要把目录放在默认继承 `BUILTIN\Users:(RX)` 的位置。部署时须用 `icacls` 对 `config/`、`data/`、`data/backup/`、`data/audit-archive/`、`logs/` **目录级**取消继承并仅授权 WinSW 服务运行账号与 `Administrators` 继承完全控制（`(OI)(CI)F`），严禁普通用户可读（防止读走 `config/application.yml` 里的 Oracle 密码以及 `aqjk.db` / 备份里的密码哈希与记住我令牌）。**特别注意**：SQLite WAL 模式会动态新建 `-wal`、`-shm` 文件，如果管理员先用 `Administrator` 跑 `init-accounts` 建了库，而 WinSW 服务后面改用低权限专用账号运行，权限不在目录级设好会导致服务报 `SQLITE_READONLY`！
  2. **`sqlite-jdbc` 原生 DLL 释放目录**：`sqlite-jdbc 3.53.4.0` 运行时会解压 `sqlitejdbc.dll` 到 `java.io.tmpdir`（WinSW 默认 `LocalSystem` 时是 `C:\Windows\Temp`，易受权限或杀软清理干扰）。在 WinSW `<arguments>` 和 CLI 包装脚本里显式加 `-Dorg.sqlite.tmpdir=D:\aqjk\tmp`（并给服务账号写权限），并在 A1b 首次部署时实测 `sqlite-jdbc 3.53.4.0` 在 2012 R2 上是否缺任何运行时 DLL。
  3. **控制台中文与 `--utf8` 编码不一致**：Cli.java:87, 334 在 `--utf8` 时只把 `out` 换成了 UTF-8，但 `confirm()` 调 `System.console().readLine()` 走的是系统控制台编码（2012 R2 CMD 默认 GBK/CP936），混用会乱码；同时 2012 R2 CMD 下切 `chcp 65001` 传中文参数（如 `--mines=张双楼`）在 Java 17 上有已知乱码问题。建议运维手册写明：**在 2012 R2 本机 CMD 直接跑（不要加 `-Dfile.encoding=UTF-8`）或统一传 12 位矿编码 / `--region=xz`**；不要在 CLI 命令里照抄 WinSW 服务用的 `-Dfile.encoding=UTF-8`。
  4. **单连接 + `VACUUM INTO` 耗时**：目前库小无感，半年积到数万条审计后凌晨 3:10 的 `VACUUM INTO` 会独占唯一连接几百毫秒到数秒，虽在凌晨影响极小，但需关注日志里是否出现 `connectionTimeout`（10s）告警。

---

### 8. 对照等保二级

**结论：对应 GB/T 22239-2019 第 7 章（7.1.4 安全计算环境）的身份鉴别、访问控制、安全审计，主体框架已达到较高水平；排除计划已排期的项（A8 HTTPS、A2 ArchUnit、A4 按矿重算、导出 `isFullyAuthenticated`、第三阶段管理/审计页）后，A1b 上线前必须补齐 4 项硬短板。**

1. **身份鉴别（7.1.4.1）——A1b 前必须补**：
   - **修掉单 IP 并发绕过登录失败次数限制 + 解锁失效**（第 4 题：`LoginAuthenticator`/`LoginGuard` 并发竞态与 `unlock` 未清 `sys_login_attempt`），否则等保"登录失败处理功能"在并发压测或解锁实测时会直接判不符合；
   - **通用账号 `xkjt` 的合规管控落地**：演示期全员共用 `xkjt` 本身不符合"身份标识唯一性"（7.1.4.1 a），A1b 交付时必须同步落实《通用账号领取台账》、密码分渠道点对点交付，并确保正式上线双轨 7 天后强制停用且永久不重开；同时注意等保"超时自动退出"测评时须按默认（不勾选记住我）验证 30 分钟超时退出。
2. **访问控制（7.1.4.2）——A1b 前必须补**：
   - **修掉 `/assets/app/**` 的 `public, immutable` 缓存头**（第 1 题）和**不勾记住我重登不清除旧 Cookie**（第 2 题），堵住公用电脑退出/切号后的越权访问口子；
   - **落地 128.4 的 NTFS 目录级最小权限 ACL**（第 7 题），确保 `config/`（三库密码）、`data/`、`data/backup/`、`data/audit-archive/` 仅服务账号与管理员可访问，避免本机低权用户直接越权读库和凭据；
   - **三员分立说明**：A1b 阶段用本机 CLI 同时承载 `user`（管理员）与 `audit`（审计员）且无身份二次核验，依赖 Windows 管理员操作隔离。A1b 前至少让 CLI 审计记下实际 Windows 登录账号（`CLI_LOCAL:<OS用户>`），正式测评前在第三阶段拆出独立 Web 管理/审计页并收回普通运维对 SQLite 文件的直接读写权。
3. **安全审计（7.1.4.3）——A1b 前必须补**：
   - 补齐 `/api/auth/password` 的锁定与拒绝审计（第 4 题）以及 `DailyJobs` 归档/备份失败的高危审计（第 7 题）；
   - 补齐归档 CSV 的**只读属性 + 原子写入 + 防公式注入**（第 7 题），防止审计记录被意外覆盖或在审计员用 Excel 查阅时触发注入；`AuditLog` 截断超长 `uri` 防止单条超长请求污染日志表。

---

### 9. 改动清单

#### P0（A1b 部署前必须改）

1. **WebConfig.java**：在 `/assets/**` 前单独注册 `/assets/app/**` 指向 `classpath:/static/assets/app/`，改为 `CacheControl.noCache().cachePrivate()`（去掉 `public` 和 365 天 `immutable`）。
2. **AqjkRememberMeServices.java + RememberMeTokens.java**：按 `series` 加锁并以 `WHERE series = ? AND token = ?` 原子 CAS 轮换令牌（影响 0 行时重查走 15 秒宽限），防止并发请求互相覆盖触发假 `REMEMBER_ME_THEFT`。
3. **AqjkRememberMeServices.java**：重写 `loginSuccess()` 在任何登录成功时清理请求残留的旧 `series`（未勾记住我时再 `cancelCookie`）；同时把 `processAutoLoginCookie()` 里的 `loadUserByUsername()` 及账号可用/未过期/密码未到期校验提前到 `rotate()` 和 `setCookie()` 之前，不合格直接删库记录。
4. **LoginAuthenticator.java + LoginGuard.java**：对同一 `(username, ip)` 增加并发串行/限流（避免 BCrypt 耗时窗口内并发 20 请求绕过单 IP 5 次锁并打爆全局锁），并把 `onFailure()` 放进 `db.tx()` 事务中。
5. **LoginGuard.java**：`unlock(username)` 在同一事务内同时清理 `sys_login_lock` 和 `sys_login_attempt`（`ok = 0`），避免全局锁解锁后错 1 次立刻再锁 15 分钟。
6. **AuthJson.java + SessionGuardFilter.java + auth.js + App.vue**：`kicked()` 和 `SessionGuardFilter` 对页面导航请求（`/` 等非 `/api/`、`/assets/app/`、`/voice/`）清理会话后放行或重定向而不吐裸 JSON，`kicked()` 补发新 CSRF Cookie；前端 `auth.me()` 显式处理 401 返回 `{ authenticated: false, reason }` 不再误抛 `Offline`。
7. **IdleTimeoutFilter.java**：把 `s.getAttribute(AuthJson.LAST_ACTIVE)` 一并包进 `try/catch (IllegalStateException)`，防止超时临界并发请求抛 500。
8. **SecurityConfig.java**：为 `SessionGuardFilter` 补 `FilterRegistrationBean` 并 `setEnabled(false)`（或抽缓存 Bean、过滤器直接 `new`），消除外层 Servlet 容器的二次注册。
9. **App.vue + auth.js**：`onActivity()` 改为 `auth.touch()` 成功后才更新 `lastTouch`（失败短冷却 10s 重试，间隔取 `Math.min(touchSeconds, idleTimeoutSeconds / 3)`）；`doLogout()` 先广播停声并 `await auth.logout()` 再切登录页，断网失败时明确提示用户。
10. **Cli.java**：未传 `--db` 且当前目录无 `config/application.yml` 时回退到 jar 所在目录，且 `user` / `audit` 子命令遇到库文件不存在时直接报错退出、不自动建空库；部署手册落实目录级 `icacls` NTFS 最小权限和 `-Dorg.sqlite.tmpdir` 参数。

#### P1（接真数据 / 开个人账号前改）

1. **AuthController.java**：`changePassword` 补 `a.expired(now)` 校验、截断 `username` 至 64 字符、补全 `LOCKED`/`DISABLED`/`CLI_ONLY`/`NOT_ALLOWED` 审计日志、把改密与 `tokens.deleteUser()` 放同一 `db.tx()` 事务并调用 `evict(a.id())`。
2. **RememberMeTokens.java + AqjkRememberMeServices.java**：`persistent_logins` 改为存令牌 SHA-256 哈希并用 `MessageDigest.isEqual` 比对（避免每日明文备份泄露免登凭据）。
3. **SecurityConfig.java + 并发会话策略**：改造超限淘汰逻辑优先淘汰已离线会话、在线会话按登录创建时间（而非 10 秒轮询刷新的 `lastRequest`）淘汰，并按 `series` 合并同机双标签页并发记住我续签，避免误踢领导或占双倍配额。
4. **ApiAnnotationCheck.java + MineAccessGuard.java**：自检覆盖全包 Controller（不仅 `/api/`）、双向精确校验 `PUBLIC_API` 与 `@PublicEndpoint`、强制 `@RequireMineScope` 方法必须声明 `AuthorizedMines` 或 `AqjkUser` 参数；`MineAccessGuard.require()` 判空避免 NPE 500。
5. **Cli.java + UserRepo.java**：`scope / passwd / disable / kick` 与 `tokens.deleteUser()` 放同一 `db.tx()`；禁止 `--generic` 用于 `ADMIN`/`AUDITOR`；`Cli` 从 `application.yml` 读 `aqjk.auth.*` 配置；审计 `actor` 改为 `CLI_LOCAL:<OS用户名>`。
6. **DailyJobs.java**：审计归档改先写 `.tmp` 再原子重命名并设只读属性、`csv()` 补 `\r` 和 Excel 公式注入前缀转义、归档/备份异常补写 `HIGH` 级审计事件。
7. **App.vue + Home.vue + LoginView.vue + index.js**：给 `<Home>` 加 `:key="homeKey"` 修复异步包加载失败恢复后的白屏；`Home.vue` 卸载时清理 `MOCK_FIRE_AT` 定时器并设 `lost = true`；`LoginView.vue` 卸载时清理 450ms `setTimeout` 且锁定用户名忽略大小写；`fetchScreen` 把断网/5xx 转为 `Offline`。
8. **vite.config.js**：把 `/src/api/index.js` 及业务组件纳入 `PRIVATE` 检查，并将异步 chunk 产出的 CSS 一并归入 `assets/app/`。
9. **AuditLog.java + SessionGuardFilter.java**：`AuditLog.log()` 截断超长 `uri`（如 500 字符）；`SessionGuardFilter.isActivity()` 排除 `GET /api/health`。

#### P2（以后再说）

1. **LoginGuard.java + LocalSchema.java**：Schema V2 为 `sys_login_lock` 加 `updated_at`，使未达 5 次的零散失败计数在超过锁定窗口后自动衰减和清理。
2. **Passwords.java**：符号类校验排除空白符与控制字符，拒绝含控制字符或首尾空格的密码。
3. **Cli.java**：`audit` 命令增加 `--level=` / `--event=` / `--user=` 筛选和条数上限（防大屏每 30 分钟的超时+续签日志淹没关键审计）；统一 `--utf8` 模式下 `confirm()` 提示的输出编码；`user enable` 对已停用的通用账号增加强提醒或禁止重开。
4. **App.vue + Home.vue + LoginView.vue**：`backToLogin()` 顺手调 `stopTone()`；接真数据后 `Home.vue` 监听 `props.user` 切号时立即清空旧矿数据重拉；若合规要求极严，登录页背景地图改用不含 12 位矿编码的纯坐标点数组。

## Claude 的核对（12-10 14:50，对照代码和 7.2.0 源码）

总体：Gemini 说的问题**基本都属实**，下面只写要补充或不完全对的地方。

- 1-1 缓存头：属实（7.2.0 `CacheControlHeadersWriter` 见响应已有 `Cache-Control` 就不写）。实际影响：公用电脑退出后，浏览器缓存里还留着首页那一包（演示数据，不是实时数据），知道文件名的人能看到。改动小，照改
- 1-2 过滤器二次注册：属实（Spring Boot 会把 `Filter` 类型的 bean 自动挂到容器上），现在靠 `OncePerRequestFilter` 跳过、没出错。改成不做 bean
- 1-3 启动自检：属实。注意不能简单扫"全部路径"——Spring Boot 自己的 `/error` 也在里面，只扫我们自己包里的控制器
- 2-1 记住我并发换令牌：属实（本机 SQLite 只有一个连接，只保证单条语句排队，"读 + 换"两步之间没锁）
- 2-2 不勾记住我重登不清旧 Cookie：属实，但触发条件比 Gemini 说的窄——开页时 `/api/auth/me` 会先用旧 Cookie 自动登进前一个人，要另一个标签页早就停在登录页才会出现。改动小，照改
- 2-3 先换令牌再查账号状态：属实，照改
- 2-4 令牌明文存库：属实（Spring 自带的 `JdbcTokenRepositoryImpl` 也存明文，但存哈希更稳妥）。Gemini 放 P1，这次重写记住我顺手做
- 3-1 被挤下线 / 账号变动后按 F5 出裸 JSON：属实（`ConcurrentSessionFilter` 和 `SessionGuardFilter` 不分路径都写 JSON），用户真会碰到。照改：页面导航改成跳回 `/?reason=…`，登录框照原因显示
- 3-2 空闲超时并发 500：属实（Tomcat 对已作废的会话 `getAttribute` 抛 `IllegalStateException`）
- 3-3 满了挤人"近乎随机"：属实（7.2.0 按 `lastRequest` 最早的挤，轮询每 10 秒刷新它）。但要满 20 处才会碰到，A1b 碰不到；同意 Gemini 放 P1（开个人账号前）
- 3-4 同机双标签页续登录占两处：属实，就是 Claude 事先看法第 2 条；P1
- 3-5 `/api/health` 算"在用"：属实，但前端不调它，顺手改。离线时被挤、下次打开靠记住我复活：属实，P2
- 4-1 并发绕过 5 次锁、打爆全局锁：属实（先查锁、bcrypt 0.25 秒后才计数，中间没锁）
- 4-2 解锁后错 1 次又锁：属实（全局锁按近 15 分钟失败条数算，解锁没清这些条）
- 4-3 改密接口 4 处：都属实
- 4-4 未满 5 次的计数永不清：属实，但只在那台电脑之后一直没登录成功过才会出现；Gemini 放 P2，改动小顺手做
- 4-5 空格算符号：属实，顺手做
- 5-1 标了 `@RequireMineScope` 却忘了过滤：属实，照改（自检要求参数里有 `AqjkUser` 或 `AuthorizedMines`）
- 5-2 `require(null)` 变 500：属实
- 5-A4 那 6 条：记进计划 A4
- 6-1 `me()` 把 401 当连不上：属实（被挤下线后的第一个请求，不管什么路径都回 401）
- 6-2 报"在用"失败后 5 分钟不重试：属实
- 6-3 退出：断网时退出没送达、公用电脑刷新又自动登进去——属实；"退出响应后到、删掉刚登录的新会话"实际碰不到（退出请求几十毫秒就回来，重新登录要先打字）。照改成先等退出结果再回登录页、失败给提示
- 6-4 首页那一包失败后白屏：属实（12-10 自查时补的重试不完整），加 `homeKey`
- 6-5 卸载后定时器：属实
- 6-6 公开包里有 11 个矿的编码和矿名：属实（登录页画点用），P2 不改。样式文件在公开目录：属实，但见下面"要用户定"B
- 7-1 在别的目录跑命令行会建空库：属实（Windows 管理员命令行默认在 `C:\Windows\System32`）
- 7-2、7-3 命令行事务、通用管理员、配置、记 Windows 用户名、审计筛选、归档只读 / 原子写 / CSV 转义 / 失败高危审计：都属实，照改
- 7-4 Windows 2012 R2 的 4 条：记进 A1b 部署清单（`-Dorg.sqlite.tmpdir` 是 sqlite-jdbc 认的参数名）
- 8 等保：和第八轮一致。"通用账号本身不满足身份唯一性"是已知的（演示期，正式上线停用）

## Claude 事先的看法（12-10 14:24 写在提问之前，原放在 xjlw 外面，对照完搬回来）

提问前自查已经修掉的（提问里告诉了 Gemini）：语音包目录登录前取会被拒、登录后头一分钟退回本机语音；首页那一包下载失败留空白屏。路径绕过（编码、双斜杠、`..`、分号参数、大小写）试过都回 401 / 400。

我自己觉得还有的问题（按严重程度）：

1. 【中高】全局锁能被人拿来锁死通用账号：任何人用 4 台电脑对 `xkjt` 各输错 5 次（15 分钟内合计 20 次），整个账号锁 15 分钟，这期间领导新登录进不去（已经登录着的、勾了记住我的大屏不受影响）。倾向：通用账号只按"账号 + IP"锁、不加全局锁；个人账号保留
2. 【中】记住我续登录的并发：会话超时那一刻同一浏览器两个请求同时到，各建一个会话，孤儿会话占"同时登录处数"，个人账号（2 处）可能把另一台挤掉。倾向：做矿上账号前处理
3. 【中】页面文件大小写：`/assets/APP/…` 现在 404 是因为文件在 jar 里（分大小写），以后改成从 Windows 磁盘目录给静态文件会绕过。倾向：加测试和注释
4. 【中】A1b～A4 之间前端是全部矿的演示数据，只看部分矿的账号也看到全部矿；命令行已提醒，正式不发矿上账号
5. 【中】命令行没有身份，审计 actor 只写 `CLI_LOCAL`。倾向：记上 Windows 用户名和主机名
6. 【低中】HTTP 明文（A8 上 HTTPS）
7. 【低】登录接口吃 CPU（换着账号名喷）
8. 【低】"在用"最多晚报 5 分钟，实际 25～30 分钟退出
9. 【低】审计量：每台大屏每 30 分钟两条
10. 【低】`isFullyAuthenticated` 隔离没做（做导出时加）

估计 Gemini 会提、但我觉得不用改的：会话放内存重启丢失、SQLite 单连接、CSRF 令牌放非 HttpOnly Cookie、bcrypt 强度——Gemini 都没提，或者结论和我一样。

## 逐条对照（Claude 事先的看法 vs Gemini）

| 事 | 结果 |
|---|---|
| Gemini 找到、Claude 自查漏掉的 | 缓存头、过滤器二次注册、记住我并发换令牌 / 重登不清旧 Cookie / 先换再查 / 明文存库、F5 出裸 JSON、超时并发 500、并发绕过锁、解锁无效、改密接口 4 处、自检 3 处、`require(null)`、前端 401 当断网 / 报"在用"不重试 / 退出 / 白屏 / 定时器、命令行目录和事务、归档——**都属实，照改**（Gemini 放 P1、P2 但改动小的，这次一起做） |
| 一致 | 第 2 条（同机并发续登录占处数）= Gemini 3-4，都说开个人账号前做；第 5 条（命令行记 Windows 用户名）= Gemini 7-2；第 6、10 条和 Gemini 一样排到后面；第 9 条 Gemini 建议 `audit` 加筛选，照做 |
| Gemini 没提、Claude 自己做 | 第 3 条（大小写）：加测试 |
| **不一致（问用户）** | **A** 第 1 条：通用账号要不要免全局锁（Gemini 只封"同一台电脑并发"，全局锁照留）；**B** Gemini 6-6 / P1-8：首页那一包的样式文件要不要也挪进"登录后才给" |

## 用户的决定（12-10 14:55）

两处都按 Claude 的建议：
- **A 通用账号免"整个账号锁定"**：通用账号（`allow_self_pwd = 0`）只按"账号 + 电脑（IP）"5 次锁 15 分钟，不加"15 分钟内各处合计 20 次锁整个账号"；个人账号照旧两层锁。理由：`xkjt` 是 14 位随机密码，靠猜猜不中，整锁只会被人拿来把领导锁在外面。"同一台电脑并发刷"的漏洞照 Gemini 堵上（同一账号同一台电脑的登录请求排队处理）
- **B 首页那一包的样式文件不挪**：只有颜色和排版、没有数据；按文件名分拣容易把登录页自己的样式也挪走

其余照 Gemini（含它放在 P1、P2 但改动小的，这次一起做）；留到"开矿上个人账号前"做的：满了挤人按登录时间而不是最近请求时间、同机多标签页续登录只算一处、离线时被挤的电脑下次打开别靠记住我复活。

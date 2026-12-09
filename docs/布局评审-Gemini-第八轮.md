# 第八轮 Gemini 评审（2026-12-09 晚，账号按矿分权限、登录页）

提示词：`评审-第八轮-提问.md`。Claude 的核对和逐题对照见文末。

## Gemini 回复原文

（用户 12-09 晚 22:40 前后贴回；读文件的那几行 "Analyzed ..." 省略：读了改版计划、screen.js、mines.js、LoginView.vue、App.vue、TopBar.vue、WingTitle.vue、MapStage.vue、LayoutA.vue 和 4 张截图）

### 1. 角色和范围

**结论：设 4 个正交功能角色（`VIEWER` / `OPERATOR` / `ADMIN` / `AUDITOR`），数据范围统一用 `scope_type`（`ALL` / `MINES`）+ 关联表 `sys_user_mine(user_id, mine_code)` 按 12 位国标矿井编码落地，不绑定 `region` 或 `db`。**

- 4 个功能角色及权限边界（满足等保二级 8.1.4.2"管理用户权限分离"与最小权限原则）：
  1. `VIEWER`（大屏监看员）：只读查看授权范围内的首页大屏/单矿页、实时报警、测点历史曲线、异常发现、每日简报（仅 `ALL` 范围可见）；不可导出 Excel、不可管理账号、不可看审计日志。适用：大屏展示终端、只看数据的领导、矿上普通值班员。
  2. `OPERATOR`（安监调度员）：拥有 `VIEWER` 全部权限 + 授权范围内的报警明细/测点历史 Excel 导出权限（后续若有报警备注/确认类写操作也归此类）。适用：集团安监部/调度室、片区安监、矿上调度工程师。
  3. `ADMIN`（系统管理员）：负责账号全生命周期管理（建号、分配角色与矿范围、启停、解锁、重置密码、强制下线）、查看系统采集与三库健康状态；不可查看、修改或删除安全审计表，不兼任日常业务操作。
  4. `AUDITOR`（安全审计员）：只读查询与导出全部安全审计日志（登录、权限变更、越权拦截、数据导出）；`scope_type` 强制为 `MINES` 且无任何授权矿，不可管理账号、不可看业务数据。
- "能看哪些矿"的表示方式：统一落到 `scope_type`（`ALL` = 集团全矿，自动覆盖未来新增矿井；`MINES` = 从 `sys_user_mine` 取明确授予的 12 位 `mine_code` 集合）。不按 `region` 或 `db` 存权限：`region` 是可调整的展示分组（张双楼刚从陕甘划出为徐州片区），`db` 是物理库位置（张双楼仍在陕甘库）；按 `region` 鉴权，改展示分组会静默越权；按 `db` 鉴权，陕甘与徐州会串矿。建片区账号时管理命令/界面提供"按片区快捷勾选"展开写入 `sys_user_mine`，运行时鉴权只认 `Set<String> allowedMineCodes`。
- SQLite 表（初始化开 `PRAGMA foreign_keys = ON; PRAGMA journal_mode = WAL; PRAGMA busy_timeout = 5000;`）：
  - `sys_user`：`id`（自增主键）、`username`（唯一，统一存小写）、`display_name`、`department`、`password_hash`（`{bcrypt}$2a$12$...`）、`prev_pwd_hashes`（最近 3 次历史密码哈希 JSON）、`role`（CHECK 4 种）、`scope_type`（CHECK ALL/MINES）、`max_sessions`（正式业务号 2、管理/审计号 1、演示通用号 20）、`allow_self_pwd`（演示通用号 0）、`enabled`、`must_change_pwd`、`pwd_changed_at`、`token_version`（改密、改范围、停用、踢人时 +1，令旧会话与记住我令牌全部失效）、`expires_at`（账号到期时间，演示通用号必填）、`last_login_at`、`last_login_ip`、`remark`、`created_at`、`updated_at`、`created_by`。
  - `sys_user_mine`：`user_id`（外键，级联删除）、`mine_code`，主键 `(user_id, mine_code)`，另建索引 `(mine_code)`。

### 2. 各类账号登录后看什么

**结论：全矿账号与多矿（片区）账号进首页大屏（后者全程按授权矿动态裁剪和重算），单矿账号直接进本矿单矿页（无全国大屏入口）；第二阶段不向矿上发放正式账号，等第三阶段 D 单矿页上线后再开放。**

- 全矿账号（`ALL`）：进 `/` 全国大屏首页，看到全部 4 片区、11 座矿井、完整地图与全部下钻功能。
- 多矿/片区账号（`MINES` 且矿数 ≥ 2）：进 `/` 首页大屏，全部元素按授权矿收敛：地图底图保持中国完整版图，但只高亮授权矿所在省份，只渲染授权矿点位、光柱、标牌与飞线（未授权矿连灰点都不画）；名册标题显示 `{N} 座矿井`，自动巡视按 `1/N` 轮换；下钻单矿页的切换列表只含授权矿；不可看全集团每日简报（隐藏入口且后端强校验 `scope_type == ALL`）。
- 单矿账号（`MINES` 且矿数 = 1）：登录后直接重定向至 `/mine/{mineCode}` 单矿页，作为全屏主工作台（不套浮层外框、去掉 11 矿切换和"返回全国大屏"），顶栏主标题切换为 `{矿名}安全监控平台`，保留时钟、报警声音、退出菜单及本矿的测点历史、报警中心、异常发现；不可访问全国大屏接口和全集团每日简报。
- `ADMIN` / `AUDITOR`：分别进管理页与审计页（第二阶段无 Web 管理页时，提示仅支持本机 CLI 运维）。
- 范围有限账号在首页各板块的计算（全部在后端重算）：`kpi` 各项只对授权矿求和，副行只列有授权矿的片区；`regions` 只返回含授权矿的片区行，且片区统计只汇总授权矿（防反推同片区未授权矿）；`sensorKinds` 每类先过滤 `mines` 再重算片区与顶层；`alarms` 先过滤再截前 40 条（严禁先截 40 再过滤）；`trend24h` 后端按矿分桶存近 48 小时逐小时计数，请求时对授权矿相加。
- 单矿页未做完前：第二阶段只做完后端隔离逻辑与自动化测试，生产环境不给矿上开正式账号；紧急兜底（领导要求提前试看单矿时）单矿账号临时复用首页大屏，后端只返回本矿，前端在 `mines.length === 1` 时隐藏自动巡视、锁定巡视卡，绝不放宽数据权限。

### 3. 后端怎么按矿过滤

**结论：权限范围取自服务端 `UserPrincipal`（辅以 10 秒内存缓存校验 SQLite 状态实时踢出），首页读内存快照实时投影，查库接口经由编译期强制凭证 `AuthorizedMines` 路由分库并恒带参数化 `MINE_CODE IN (...)`，越权一律返回 403 并记审计，通过"编译隔离 + 启动自检 + 跨矿测试矩阵"三道防线防漏。**

- 范围来源：登录时 `UserDetailsService` 从 SQLite 装配不可变 `UserPrincipal`（`userId`、`role`、`scopeType`、`allowedMineCodes`、`tokenVersion`）存入 `HttpSession`；每次请求经 `UserStatusCheckFilter` 比对内存缓存（TTL 10 秒，改权限/停用/改密时主动驱逐并 `token_version` +1），发现停用或 `tokenVersion` 变了立即销毁会话返回 401，权限变更 10 秒内生效。
- 首页接口：采集线程写一份按 `mineCode` 索引的全量只读快照（同时预构建 `ALL` 范围的成品 DTO 随快照原子替换）；受限账号由 `ScreenProjectionService.project(snapshot, scope)` 过滤重算（11 矿单次 < 0.5ms），可按 `(snapshotVersion, sortedMineCodes)` 短缓存。
- 查询接口：① 防 IDOR：按测点查询时不信前端的 `mineCode`，先从内存 `SensorRegistry`（三库 `SENSOR_INFO` 约 1.5 万行，10 秒刷新）核实测点真实归属矿再鉴权；② 未传矿筛选默认查全部授权矿，显式传了未授权的矿或交集为空的片区直接判越权，不静默返回空；③ 按 `MineCatalog`（code → db）把目标矿按库分组，只查相关库，每条 SQL 无条件带参数化 `MINE_CODE IN (...)`（尤其 sg 库，防陕甘 3 矿和张双楼互串）。
- 越权：HTTP 403 + 脱敏 JSON `{"code":"FORBIDDEN","message":"无权访问该矿井数据"}`（不暴露矿/测点是否存在），写 `sys_audit_log` 一条 `ACCESS_DENIED`（操作人、IP、URI、参数、授权范围）。
- 防漏三道防线：① 编译期：只读凭证类 `AuthorizedMines`（构造器包级私有，只能由 `MineAccessGuard.resolve(UserPrincipal, requestedMines)` 签发），裸 `DataSource` / `JdbcTemplate` 限在 `infra.oracle` 包内（只白名单采集器能拿全量），面向用户请求的 Repository 方法首参必须是 `AuthorizedMines`；② 启动期：`@EnableMethodSecurity`，所有 `/api/**` 必须标注 `@RequireMineScope` / `@AdminOnly` / `@AuditorOnly` / `@PublicEndpoint` 之一，启动时扫描 `RequestMappingHandlerMapping`，有未标注的直接终止启动；③ 测试：ArchUnit 禁止 controller / service 直接依赖 `JdbcTemplate`、`DataSource`、`FullScreenSnapshot`；MockMvc 跨矿矩阵（全矿、新疆片区、新安单矿、张双楼单矿、审计员），重点同库跨矿互测（新安查张双楼、张双楼查新安必须 403 + 审计），递归扫描 `/api/screen` 响应不得出现未授权矿编码或矿名，并校验所有 `/api/**` 都在测试清单里。

### 4. 会话、记住我、超时

**结论：会话放 JVM 内存（`HttpSession`），空闲超时严格 30 分钟且将 `GET /api/screen` 轮询排除出活跃续期；开启持久化"记住我"（令牌存 SQLite、7 天绝对有效、默认不勾选、仅 `VIEWER`/`OPERATOR` 可用且限定只读操作）；正式业务账号限 2 处并发（管理/审计 1 处，演示通用号 20 处），从而同时满足"大屏全天不掉线"与"等保 30 分钟超时退出"。**

- 轮询和超时的矛盾：自定义 `IdleTimeoutFilter` 放在 `SecurityContextHolderFilter` 之后、`RememberMeAuthenticationFilter` 之前；会话里记 `LAST_ACTIVE_AT`，`GET /api/screen` 定死为后台轮询、不更新它；前端监听真实交互（鼠标/键盘/点击）节流每 5 分钟 `POST /api/auth/touch`，以及非轮询业务请求，才刷新。超过 30 分钟销毁会话：没勾记住我（含 `ADMIN` / `AUDITOR`）→ 401 回登录页，静置 30 分钟准时退出；勾了记住我（`VIEWER` / `OPERATOR`）→ 紧接着由 `RememberMeAuthenticationFilter` 用 SQLite 令牌静默重建会话，大屏全天不闪、不弹登录、不中断报警；靠记住我续签的会话用 `isFullyAuthenticated()` 隔离，只能看屏和常规查询，不能改密码或大批量导出。
- 数值：会话存嵌入式 Tomcat 内存（避免每 10 秒写 SQLite 引发 `SQLITE_BUSY`），`server.servlet.session.timeout=30m`，Cookie `HttpOnly`、`SameSite=Lax`。记住我用 `PersistentTokenBasedRememberMeServices` + 自定义 SQLite 令牌表 `persistent_logins(series, username, token, prev_token, rotated_at, expires_at)`；7 天固定绝对有效期；默认不勾（防矿上公用值班机误留免登态）；仅 `VIEWER` / `OPERATOR` 可用，`ADMIN` / `AUDITOR` 后端忽略；令牌轮换保留旧令牌 15 秒宽限，防同一浏览器并发请求误触 `CookieTheftException` 踢人，超过 15 秒的旧令牌重放就吊销并记高危审计。
- 并发登录：`sys_user.max_sessions` + `SessionRegistry`（`maxSessionsPreventsLogin = false`，超限踢最早的）：正式业务账号 2 处，`ADMIN` / `AUDITOR` 1 处，演示通用号 20 处。
- 会话过期：`/api/**` 未认证一律 401 + JSON 原因码（`SESSION_EXPIRED` / `KICKED_OUT` / `UNAUTHORIZED`），不返回 302 登录页；前端统一拦截 401：停轮询、`stopSpeak()` 停声音、`BroadcastChannel('aqjk-auth')` 同步退出其他标签页、无弹窗切回登录页（清掉大屏旧数据）、提示行橙色写原因；网络断开、502/503 不退登，只提示连接中断并每 10 秒重连。
- jar 重启：勾了记住我的大屏下一次轮询带 Cookie 自动重建会话、不掉回登录页；没勾的回登录页。

### 5. 密码、锁定、审计、传输与 CSRF

**结论：`BCrypt(12)` 存哈希，密码 10～64 位 4 选 3 + 90 天强制改密；按 `(username + IP)` 错 5 次锁 15 分钟（叠加全局单号 20 次锁 15 分钟）；SQLite 只追加审计留 180 天仅 `AUDITOR` 可查；第二阶段 A8 正式上线前以内部根 CA 上 HTTPS（端口 18443）；全程开启 SPA Cookie CSRF + `SameSite=Lax`。**

- 密码：`DelegatingPasswordEncoder` 默认 `BCryptPasswordEncoder(12)`；长度 10～64（且 UTF-8 ≤ 72 字节），大小写、数字、特殊字符 4 类至少 3 类，不能含用户名，内嵌 100 条常见弱口令（含 `xkjt` / `xukuang` / `admin` 等变体）；强制 90 天有效期，到期前 15 天起顶栏提醒，满 90 天登录时在登录卡内强制改密，新密码不得与最近 3 次重复。
- 锁定：第一层按 `(username, client_ip)` 连续输错 5 次锁该组合 15 分钟（存 SQLite `sys_login_attempt`，某人在自己电脑输错不会锁死别的电脑上的领导，重启后仍有效）；第二层同一 `username` 在任意 IP 15 分钟内累计失败 20 次，全局锁该账号 15 分钟并写高危审计（`ADMIN` 可提前解锁）；账号不存在时也做一次假 BCrypt（恒定耗时），计数和提示文案完全一样。
- 审计：记认证全事件（成功、失败及原因、记住我续签、主动退出、超时退出、顶号下线）、账号与权限变更、越权 403、Excel 导出明细、审计查询本身；不记 10 秒一次的正常轮询。存 SQLite `sys_audit_log`，应用层只允许 INSERT，在线留 180 天；每天凌晨先把满 180 天的归档成只读压缩 JSON/CSV（至少留 1 年）再清理，随 SQLite 每日冷备。只有 `AUDITOR` 能查和导出。
- 传输：不在 HTTP 上做前端公钥假加密；A1b 演示期短暂跑 HTTP 仅限内网，第二阶段 A8 真数据上线前切 HTTPS。证书优先集团信息中心内网 CA，没有就用 OpenSSL 自建 10 年期内部根 CA、签 2 年期服务器证书（ECDSA P-256 或 RSA 2048，SAN 写 `IP:10.208.128.4` 和内网域名），不用无 CA 链的裸自签证书。jar 嵌入式 Tomcat 用 PKCS12 监听 18443（TLS 1.2/1.3），18080 做 301 跳过去，Cookie `Secure=true`、开 HSTS；根证书交 IT，随 Edge `AutoplayAllowlist`、防休眠策略一起通过 GPO 或装机导入。
- CSRF：全程开。`CookieCsrfTokenRepository.withHttpOnlyFalse()`（`XSRF-TOKEN`）+ SPA 的令牌处理（Xor 和明文头都认），访问 `/api/auth/me` 或首屏时先种下 Cookie；前端 fetch 对所有 POST / PUT / PATCH / DELETE（含登录、退出）自动带 `X-XSRF-TOKEN`；改状态的接口禁止用 GET。

### 6. 通用账号与账号治理

**结论：演示通用账号仅给 `OPERATOR` + `ALL`（绝不给 `ADMIN`/`AUDITOR`），禁止自助改密并设 90 天自动到期；第二阶段不做 Web 账号管理页，用 jar 内置本机 CLI 管理并在 128.4 交互式初始化 3 个账号；正式上线发放实名个人账号双轨 7 天后强制停用通用账号。**

- 通用账号：`OPERATOR` + `ALL`；账号名用业务语义如 `xkjt`（不用 admin/root）；`max_sessions = 20`；`allow_self_pwd = 0`（防某人顺手改密导致领导和其他人集体登不进去）；`must_change_pwd = 0`；允许勾记住我；`expires_at` 建号起 90 天后自动过期拒绝登录。
- 密码：初始化工具生成 14 位高熵随机口令（大小写 + 数字 + 符号）；不进 Git、不写文档、不发大群；账号名和密码分渠道点对点交付，建《通用账号领取台账》登记领取人。
- 正式上线：第三阶段末给领导、集团安监/调度与各矿开实名个人账号（一人一号）→ 双轨并行 7 天（期间协助领导电脑 Edge 换绑个人账号）→ 通用账号 `enabled = 0`、`token_version += 1`、清空全部 `persistent_logins`，保留记录行关联历史审计，永久禁止重新启用。
- 谁来管：集团信息中心/平台运维持 `ADMIN` 管账号，集团安监部/调度室负责矿上开号审批，安全合规岗独立持 `AUDITOR`；矿上不设管理员。
- 第二阶段不做 Web 账号管理页（3 个账号，CRUD 投入产出低还多暴露一组高危接口）：jar 内置本机 CLI（`java -jar aqjk.jar user create|scope|passwd|unlock|disable|kick|list`），直接操作本机 SQLite（同样走口令校验、BCrypt(12)、`token_version` 递增、写 `actor=CLI_LOCAL` 审计）；第三阶段末批量发矿上账号前再上极简 `/admin/users`、`/audit` 页面和普通账号"修改本人密码"弹窗。
- 初始账号：禁止启动时自动插入硬编码默认密码；首次部署后在 128.4 本机执行一次性交互命令 `java -jar aqjk.jar init-accounts`（`sys_user` 非空就拒绝），生成 `sysadmin`（ADMIN）、`sec_auditor`（AUDITOR）、`xkjt`（演示通用号），强密码只在本机终端输出一次，不落盘明文；服务目录 `config/` 和 SQLite 数据目录用 NTFS 权限只给服务账号和本机管理员。

### 7. 登录页评审

**结论：当前样稿打 8.0 / 10 分（与首页风格高度统一，克制高级且严守登录前不露数据）；保持登录框在右侧及保留左下介绍，必须优先补回南海诸岛小框（合规红线）、让登录页脱离 0.71 倍刚性缩放保 1366×768 清晰度、修复锁定态/大写锁定/SPA 无缝转场，并右移卡片拉开与地图调度中心的距离。**

- 加分：直接复用 TopBar（深空顶光 + 水平光轴 + 数黑体）、WingTitle 与 2D 底图/飞线，`decor` 下全部等高青色、无标牌无数字，和首页一脉相承，科幻感干净不浮夸。
- 扣分：① 漏掉南海诸岛小框（-0.8）：`decor` 把 `<ScsInset />` 一并隐藏，地图版图缺失，国企平台必须立即补回；② 卡片紧贴调度中心且右暗幕过宽（-0.4）：卡片左沿 x=1322，紧挨徐州飞线汇聚点、盖住渤海湾与华东沿海，右侧 820px 暗幕几乎把东北三省压黑；③ 锁定态与大写锁定交互缺陷（-0.4）：锁定了按钮仍亮着可点、没有倒计时；报"账号或密码不对"却只红了密码框；有错误时会把大写锁定提示盖住；④ 1366×768 缩放后辅助字号过小（-0.4）：0.71 倍后 13px 辅助文案约 9.2px、14px 标签和报错约 9.9px。
- 布局：登录框保持放右边（居中会挡死地图和全部飞线）；只需右移卡片 + 微左移背景地图。左下介绍保留：顶行改"集团安全监控 · 统一联网平台"，大标题改"全域感知 · 实时预警"（避免和顶栏主标题字眼重复），其余保留。
- 交互：记住我默认不勾，说明改"7 天内本机免登录"，加 `title="公用电脑请勿勾选；管理员账号不可使用"`；大写锁定从提示行剥离，改成密码框内眼睛左侧的 `CAPS` 徽标；认证失败两个框都标红、卡片轻微水平抖动、清空密码并聚焦密码框，一输入就清红；锁定期间禁用登录按钮并显示按服务端解封时间的秒级倒计时，换输入别的账号时解除禁用；支持 `?reason=expired` / `kicked` 在提示行用橙色写"登录已超时，请重新登录" / "账号已在其他位置登录，请重新登录"；登录成功去掉 `location.href = './'` 硬刷新（防黑闪、免重复加载地图），改 SPA 视图切换，并在点"登录"的回调里趁真实点击调 `initAudio()` 解锁音频——从登录页进首页后 Edge 不用再提示"点一下页面才能出声"。
- 1366×768：字确实太小，但不另做页面。让 `<LoginView>` 脱离 `.screen` 的缩放，直接占满视口，`@media (max-width: 1599px)` 下收紧，表单内文字真实像素 ≥ 13px。
- 修改清单：
  1. 【P0】补回南海诸岛小框：`decor` 下保留 `<ScsInset />`，登录页把位置挪到 `right: 560px; bottom: 52px`（尺寸 96×158 不变）。
  2. 【P0】脱离等比缩放 + 1366 响应式 + SPA 转场：`@media (max-width: 1599px)` 下卡片 `width: 396px; right: 48px; top: 50%; transform: translateY(-48%); padding: 24px 30px 20px`，输入框 `height: 44px; font-size: 16px`，按钮 `height: 46px; font-size: 18px`，标签/提示/脚注 13px，左下 h2 降为 36px（`line-height: 44px; letter-spacing: 5px`）；登录成功转场 900ms → 450ms（卡片 380ms `cubic-bezier(0.4, 0, 1, 1)` `translateX(36px)` 淡出，左下/页脚 280ms 淡出，同时预取首屏数据、解锁音频）。
  3. 【P0】锁定态、输错态、大写锁定、记住我：`remember` 默认 false；`.dim` 文案"7 天内本机免登录"，颜色 `#6f8fb3` → `#89a8cb`（13px）；锁定态按钮禁用，文字"已锁定 (MM:SS)"，背景 `rgba(92, 34, 46, 0.55)`，边框 `1px solid rgba(255, 107, 127, 0.45)`，字色 `#cfa5ac`，隐藏扫光；输错态两框加 `.bad`（边框 `rgba(255, 107, 127, 0.85)`），卡片 `shake`（0/100%: 0；20/60%: -6px；40/80%: 6px，320ms ease-in-out）；`CAPS` 徽标在 `.eye` 左侧 `margin-right: 4px`，高 22px，内边距 `0 6px`，12px，字色 `#ffb066`，底色 `rgba(255, 176, 102, 0.14)`，边框 `1px solid rgba(255, 176, 102, 0.5)`，淡入淡出 150ms。
  4. 【P1】卡片与调度中心拉开：1920 下卡片 `right: 96px; top: 268px; width: 428px; padding: 28px 34px 22px`；登录页地图中心左移到 `layoutCenter: ['42%', '54%']`（原 `['50%', '55%']`）；右暗幕 820px → 660px（0% `rgba(3, 9, 22, 0.92)` → 45% `rgba(3, 9, 22, 0.72)` → 100% 透明）。
  5. 【P1】左下文案去重、灰字提亮：`.regions` `#6f8fb3` → `#84a4c7`，`.help` `#5f7fa3` → `#7b9abb`，`.foot` `#4f6a8c` → `#6b88ab`。
  6. 【P2】按钮和扫描线：`.go` 背景 `linear-gradient(180deg, rgba(40, 188, 255, 0.52), rgba(14, 114, 214, 0.68))`、边框 `1px solid rgba(110, 226, 255, 0.85)`、悬停 `box-shadow: 0 0 32px rgba(56, 204, 255, 0.42), inset 0 1px 0 rgba(255, 255, 255, 0.45)`；按钮扫光透明度 0.35 → 0.26；卡片扫描周期 9s → 12s、峰值透明度降到 0.24。

### 8. 最可能踩的 5 个坑

**结论：头号风险是陕甘同库（张双楼与陕甘 3 矿）及测点 IDOR 导致的静默串矿越权，其次是通用账号失控、轮询与超时/记住我并发冲突、SQLite 写锁争用，以及 HTTP 明文与登录页地图合规遗漏。**

1. 【严重】同库串矿与测点 IDOR 穿透 → 查询层强制传 `AuthorizedMines`、每条 SQL 恒绑 `MINE_CODE IN (...)`，测点类接口先经内存 `SensorRegistry` 反查归属矿。
2. 【高】通用账号固化成"永久共享超管"或被误改密/误锁定波及领导 → 限定 `OPERATOR + ALL`、禁止自助改密、90 天自动到期、按 `(username, IP)` 锁定，实名账号双轨 7 天后立刻停用。
3. 【中高】10 秒轮询破坏等保超时测评，或记住我并发续签触发 `CookieTheftException` 集体踢下线 → `GET /api/screen` 不算活跃、`IdleTimeoutFilter` 放在 `RememberMeAuthenticationFilter` 之前、旧令牌 15 秒宽限。
4. 【中】SQLite 写锁引发 `SQLITE_BUSY` → WAL + `busy_timeout=5000` + 单写连接，会话放 JVM 内存，轮询不写审计和会话表。
5. 【中】长期 HTTP 明文 + 登录页地图缺南海诸岛 → 立刻补回 `<ScsInset />`，A8 上线前上 HTTPS（18443、`Secure=true`），借 IT 下发 Edge 策略时同步导入根证书。

## Claude 的核对（12-09 22:45）

- **南海诸岛小框：Gemini 说得对，是我的硬伤**。`decor` 把 `<ScsInset />` 和标牌、图例一起藏了，登录页的中国地图缺南海诸岛。不问用户，直接补。
- "等保二级 8.1.4.2"：GB/T 22239-2019 里第 8 章是**第三级**，第二级是第 7 章，编号写错了。二级的访问控制里也有"授予管理用户所需的最小权限，实现管理用户的权限分离"这一条（按常见解读；原文没核对到），所以分出管理员、审计员的结论不受影响。
- "Spring Security 7 官方 `SpaCsrfTokenRequestHandler`"：6.x 文档里这是示例代码里自己写的类，7.0 起官方有 `csrf.spa()`，直接用它。结论不变。
- 1366×768 下字号：按 0.71 倍算，13px → 9.2px、14px → 9.9px，算得对。
- 登录卡片左沿 x=1322：对（`right: 150px` + 宽 448）。
- "趁点登录解锁音频"：现在页面一加载就在 window 上挂了"第一次点击 / 按键就解锁"的监听，点登录本身就会解锁；关键是**登录成功后不能整页刷新**（刷新后是新页面，又要点一下）——所以要改成不刷新、直接切到首页。

## 逐题对照（Claude 事先的选择 vs Gemini）

| 题 | 一致 / Gemini 补细节（直接照做） | 不一致（问用户） |
|---|---|---|
| 1 角色和范围 | 范围按矿编码记、不按片区 / 库；片区账号 = 勾一个片区展开成几个矿 | **A** 角色：我 3 个（管理员 / 集团 / 矿上）；Gemini 4 个（看屏 / 调度含导出 / 管理员 / 审计员），"看哪些矿"另外记 |
| 2 各类账号看什么 | 完全一致；Gemini 补了各板块怎么重算（先过滤再截 40 条、趋势按矿分桶）、片区账号看不到全集团简报、单矿页做好前不发矿上账号 | — |
| 3 后端过滤 | 完全一致；Gemini 补了编译期凭证类、启动自检、ArchUnit、测点反查归属矿、改权限 10 秒内生效 | — |
| 4 会话、记住我 | 会话放内存、401 + 前端回登录页、重启后记住我自动续上；Gemini 补了停声音、多标签页一起退、断网不算退出；并发登录 20 / 2 / 1 处 | **B** 大屏开着算不算"在用"：我算（开着就不退）；Gemini 不算（30 分钟没动鼠标键盘就退，靠记住我自动续上）。**C** 记住我：我 30 天、默认勾；Gemini 7 天、默认不勾、管理员不能用 |
| 5 密码、锁定、审计、传输 | bcrypt（强度 10 → 12）、复杂度改严（10 位起、4 类里占 3 类）、按"账号 + 电脑"锁 15 分钟再加全局 20 次、审计 180 天 + 归档 1 年、只有审计员能看、A8 前上 HTTPS、CSRF 开 | **D** 定期改密码：我不强制；Gemini 强制 90 天、不能和最近 3 次一样 |
| 6 通用账号 | 不给管理员权限（给"调度"：全矿 + 能导出）、禁止自己改密码、14 位随机密码、正式上线双轨 7 天后停用、第二阶段用命令行管账号、初始账号用一次性命令建（不用配置文件） | **E** 通用账号 90 天自动到期：Gemini 新提的，我没有 |
| 7 登录页 | 南海诸岛（硬伤）、1366 下不缩放、锁定 / 输错 / 大写锁定、卡片和地图位置、文案、颜色、按钮——全部照改 | 记住我的默认勾不勾、几天跟 C 走 |
| 8 风险 | 一致，Gemini 多了"SQLite 写锁" | — |

## 用户的决定（12-09 22:50）

5 处不一致**都按 Claude 的建议**：
- **A 角色**：按 Gemini 分 4 种——`VIEWER` 看屏、`OPERATOR` 调度（多一个导出）、`ADMIN` 管理员（管账号、看不到审计）、`AUDITOR` 审计员（只看审计、看不到业务数据）；"能看哪些矿"另外记（`scope_type` ALL / MINES + `sys_user_mine`）
- **B 空闲超时**：按 Gemini，`GET /api/screen` 轮询不算"在用"，30 分钟没动鼠标键盘（前端每 5 分钟最多 `POST /api/auth/touch` 一次）就销毁会话；勾了记住我的紧接着由记住我静默续上，大屏照样整天开着
- **C 记住我**：默认**不勾**（防矿上公用电脑），领导电脑第一次登录时勾上；**连续 7 天没用才失效**（每用一次续 7 天——Spring `PersistentTokenBasedRememberMeServices` 本来就按"上次使用时间 + 有效期"判断，不要改成 Gemini 说的"登录满 7 天必定失效"，那样开着的大屏每 7 天被踢回登录页、报警声音跟着停）；只有 VIEWER / OPERATOR 能用；令牌轮换留 15 秒宽限；登录页说明写"7 天内本机免登录"，再提示"大屏长时间展示请勾选"
- **D 定期改密码**：个人账号每 90 天强制改、不能和最近 3 次一样；**通用账号不强制**（`allow_self_pwd = 0`，正式上线就停）
- **E 通用账号不设自动到期**（到期那天领导突然登不进去、大屏报警也停）；正式上线清单里写死"停用通用账号"（双轨 7 天后停）

其余照 Gemini 做（见上面"逐题对照"左列和第 7 题修改清单）。

# 第十二轮评审：审 A4 + 定 A5 的样子 + 补 A6 清单（Gemini 回复存档）

- 提问：`docs/评审-第十二轮-提问.md`（9 问）；截图 `docs/第十二轮材料/`
- 用户 12-11 01:10 在 Antigravity 里问 Gemini，回复贴回来；下面依次是：Gemini 原文、Claude 核对（12-11 01:15 看代码 + 只读查库）、Claude 事先的看法（问 Gemini 之前写的，原放在仓库外）、逐条对照、用户的决定
- Gemini 回复前面那一串"Analyzed …/Ran …"（它读了哪些文件、跑了什么）没抄进来：读了提问列的全部材料，加 `SecurityConfig`、`ApiAnnotationCheck`、`MineAccessAdvice`、`MapStage3D` 部分、`build-list.mjs`，从协议 PDF 里提取了表 B-2、看了补充 .doc

## Gemini 原文

以下基于对后端 A4/A3/权限代码、测试、前端组件及《煤安监办〔2019〕42号 附件2》附录 B.2 原文的实际核查，给出第十二轮评审结论（只读，未修改任何文件）。

---

### 一、审 A4

#### 1. 按矿过滤有没有漏洞

**结论：按矿数据隔离主干严密（快照不出 `screen` 包、先挑矿再算全部汇总、先挑矿再截已结束 40 条、跨片区不泄露），未发现越权串矿漏洞；但 `ScreenProjector` 缓存存在并发下“旧版本回写覆盖新版本”的中危竞态，且 `ScreenApiTest` 漏测了角色拦截、轮询不续命、跨号缓存隔离和数值汇总断言。**

- **中 · ScreenProjector.java#L95-L111 · `AtomicReference<Gen>` 换代只判 `!equals`，并发下会被迟到线程用旧快照版本倒灌覆盖新缓存**
  - **什么情况下出错**：当前缓存为 `[v1, v1, v1]`。线程 A 在 96 行读到 `[v2, v1, v1]` 后被抢占；几毫秒后陕甘库完成一轮，线程 B 读到 `[v2, v2, v1]` 并成功 CAS 写入缓存。随后线程 A 恢复执行到 101 行，发现 `[v2, v2, v1] != [v2, v1, v1]`，在 103 行 CAS 成功——把刚建好的新缓存 `[v2, v2, v1]` 倒退覆写成旧的 `[v2, v1, v1]` 并把旧视图放进缓存，导致后续请求读到倒退数据或再次丢弃缓存抖动。
  - **怎么改**：增加单调递增判断 `isNewer(versions, g.versions())`（`g.versions()` 为空，或等长且每位 `>=` 且至少一位 `>`）；只有 `isNewer` 为真才执行 `compareAndSet(g, fresh)`；若读到的 `versions` 比缓存旧，直接 `return build(snaps, key)` 不动缓存。顺手在 `build()` 返回的各列表外层包 `List.copyOf`（防止缓存对象内的 `ArrayList` 意外被改动）。
- **中 · ScreenApiTest.java#L99-L186 · 集成测试有 4 处覆盖缺口**
  - **什么情况下出错**：
    1. 未测试 `ADMIN` / `AUDITOR` 角色调 `/api/screen` 返回 403（虽然 `CLI_ONLY` 拦了网页登录，但未在接口层回归验证 `@RequireMineScope` 的 `@PreAuthorize`）；
    2. 未测试连续调 `GET /api/screen` 不刷新 `HttpSession` 的 `LAST_ACTIVE`（第十轮第 5 题第 3 条：防路径变更破坏 30 分钟空闲超时）；
    3. 未在**同一个测试方法内**顺序执行 `xkjt` → `zhang` → `xinan` → `xkjt`，显式验证同快照版本下缓存键按矿集合隔离不串号；
    4. `只看张双楼` / `只看新安` 只做了字符串 `doesNotContain` 断言，未校验 `kpi.alarmNow` / `alarmToday` / `sensorKinds` / `trend24h` / `health` 的数值确实只含本矿。
  - **怎么改**：在 `ScreenApiTest` 补齐上述 4 项断言（角色可用 MockMvc `user(...)` 注入验证）；并补充一组**同片区部分矿账号**（如只给郭家河+新安、不给百贯沟），验证 `regions[0].total == 2` 且不含百贯沟数据。
- **低 · ScreenProjector.java#L402-L408 · 张双楼单矿账号的 `health` 会看到库名 `"陕甘库"`**
  - **什么情况下出错**：张双楼在徐州片区、数据在陕甘库，`health[0]` 返回 `{ key: "sg", name: "陕甘库" }`。这不泄露陕甘片区任何矿的数据，但 A5 前端若直接把 `health.name` 拼上屏幕，徐州片区/张双楼用户会看到“陕甘库连接中断”而困惑。
  - **怎么改**：后端可保持原样，A5 前端对单矿账号（或只有一个授权库的非全矿账号）展示“数据连接中断/滞后”而不直接透出物理库名“陕甘库”。

---

#### 2. 返回的口径

**结论：曲线按 `commonNow` 对齐整点、已结束报警先挑矿再按结束时间截 40 条、开关量按标准 B.2 字典（核对 PDF 表 B-2 全部 17 项 0/1/2 定义均准确）整体合理；但查出 2 处高危口径失真（汇总全未载入时返 `0` 违背“没取到是 `null`”、报警未载入把在线矿扣出 `minesOnline`）和 4 处中低边界问题。**

- **高 · ScreenProjector.java#L241-L269、#L286-L300、#L394-L400、ScreenView.java#L13-L17 · 汇总字段（`kpi`、`regions`、`sensorKinds`、`trend24h`）把“全部来源都未载入”算成了 `0`，违背“没取到是 `null`”**
  - **什么情况下出错**：新疆库启动起就断连（5 个矿全 `null`），因为每个片区恰好对应唯一一个库，`regions[0]`（新疆片区）却返回 `online: 0, sensors: 0, sensorsOnline: 0, alarmNow: 0, faultNow: 0, alarmToday: 0`；`sensorKinds[].regions[0]` 返回 `total: 0, online: 0`（前端当成“没装传感器”显示灰色 `—`）；所有授权库报警均未载入时，`kpi.alarmNow/alarmToday` 返回 `0`、`trend24h` 返回 24 个 `0`（画出一根贴地 0 报警曲线）。
  - **怎么改**：`ScreenView` 中 `Kpi`、`RegionRow`、`KindRow`、`KindRegion`、`HourRow` 的计数字段改为包装类型 `Integer`；`sum()` / `kindSum()` 改为“全部元素都是 `null` 时返回 `null`，有至少一个非 `null` 才相加”；`hours()` 在所有授权矿的 `f == null || f.events() == null` 时返回 24 个数值全为 `null` 的 `HourRow`。
- **高 · ScreenProjector.java#L173-L177、#L237-L239 · 实时已载入、仅报警未载入时，把在线矿扣出 `minesOnline` / `regions[].online`**
  - **什么情况下出错**：开机头 2 秒报警全量未完成，或某库实时表正常但当年报警表异常（`realtimeLoaded=true, offline=false, alarmsLoaded=false`）。第 176 行把矿的 `status` 设为 `"unknown"`（不把未知报警伪装成“正常”，这点是对的），但第 238 行 `onlineStatus` 排除了 `"unknown"`，导致同一行片区概况出现 **“在线 `0/3`，测点在线率 `100.0%`”** 的自相矛盾，顶部“在线矿井”也掉成 `7/11`。
  - **怎么改**：保留 `status = "unknown"`（不给假“正常”），但 `onlineStatus` 改为按 `Picked` 判断 `p.f() != null && p.f().realtimeLoaded() && !p.f().offline()`（矿是否在线只取决于实时上传，不取决于报警表）；且当某片区全部矿 `!realtimeLoaded` 时，`regions[].online` 返回 `null`。
- **中 · ScreenProjector.java#L151-L157、首页接口字段.md#L109 · 用全局 `updateTime` 减单矿 `lastTime` 算“最后上传 X 前”，在单库断连或三库时钟有偏差时会给出错误时长**
  - **什么情况下出错**：① 托管库 `10:00` 断连、`10:25` 其余两库正常，`updateTime = 10:25`，森泰冻结的 `lastTime = 09:59:40`，差值显示“最后上传 25 分钟前”，看起来像森泰离线 25 分钟而非托管库断连；若三库全断，`updateTime` 冻结，差值永远卡在“20 秒前”；② 若新疆库比陕甘库快 2 分钟，陕甘 4 矿常年显示“最后上传 2 分钟前”。
  - **怎么改**：`commonNow` 仍用于跨库合并 `trend24h` 和曲线对齐（合理）；但前端计算单矿“最后上传 X 前”**不要用顶层 `updateTime`**，应改为用**该矿所在库的 `health.dataTime` 减 `mine.lastTime`**（同库时钟、零跨库偏差）；当该库处于滞后/中断时，直接改显库停滞时长（见第 6 题）。
- **中 · ScreenProjector.java#L68-L69、#L356-L360 · 甲烷/CO 馈电异常（`003`）已定出报警时刻，但 `value` 返回 `null`**
  - **什么情况下出错**：近 30 天真实库有 14 次井下甲烷馈电异常（`003`），`003` 不在 `VALUE_TYPES` 中，返回 `value = null`。A6 接入后，报警时刻横幅既需要防 `value == null` 崩版面，领导看到“甲烷馈电异常”时也最急切想知道此刻甲烷浓度是多少（0.00% 还是 1.60% 风险完全不同）。
  - **怎么改**：对**进行中**且 `e.gas() != null` 的 `003`（馈电异常），若决定不污染 `value` 语义则保持 `null` 并由前端隐藏读数槽，或直接把此刻实时浓度 `a.value()` 赋给 `value`（前端标“当前读数”）；同时建议 `SensorTypes.unit(e.unit(), st, e.gas())` 传入 `e.gas()`，让玉华 `0044` 在报警表单位为空时也能兜底补出 `"%CH4"`（目前 ScreenProjectorTest.java:193 显示它会返回空串 `""`）。
- **中 · ScreenProjector.java#L181-L185 · `coTrendAlarm` 在 `alarms` 未载入时丢弃 `coAt.alarm`，且未排除 `ALARM_MAX <= 0`**
  - **什么情况下出错**：① 实时已载入、报警未载入时，`events == null`，`coLine` 保持 `null`，巡视卡切到 CO 曲线后画不出报警线；② 若近 24 小时峰值最高那次 CO 超限测点的 `ALARM_MAX` 在库里误填 `0`（改版计划已证实存在此类测点），`top.alarmValue() != null` 命中 `0.0`，不再回退 `co.alarm()`。
  - **怎么改**：把 `topCoOver` 移到三元判断里（`events == null ? null : topCoOver(events, now)`），且只认 `> 0` 的 `alarmValue`，否则回退 `co != null && co.alarm() != null && co.alarm() > 0 ? co.alarm() : null`。
- **低 · ScreenProjector.java#L167 vs AlarmTally.java#L57、SnapshotBuilder.java#L158 · 预警 `009/010` 口径不统一 + 持续超 52 小时后刚恢复的报警进不了“最近恢复”**
  - **什么情况下出错**：① 现阶段全集团近 30 天预警为 0 条无影响，但将来有矿报 `009` 时会出现“当前报警 1 条、今日报警 0 次、曲线 0”；② 某断线/停扇持续 3 天后刚刚恢复，因 `start < now - 52h` 且已不在 `liveKeys`，从“进行中”消失却不会出现在“最近恢复”。
  - **怎么改**：`SnapshotBuilder.java:158` 补充 `|| (e.ended() && e.end() != null && !e.end().isBefore(eventsFrom))`；`WARN` 口径因当前 0 条，在文档注明或留到有矿上报预警时再统一。
- **需要查库确认什么**：
  1. 三个 Oracle 库的 `sysdate` 与 128.4 后端本机时钟之间的实际差值（确认都在秒级而非分钟级，避免 `commonNow` 引起跨零点提前归零）。
  2. 近 30 天井下甲烷的 14 条 `003`（馈电异常）在 `SENSOR_ALARM_2026` 中 `MAX_VALUE` 是空、0 还是真实浓度。
  3. 真库中 CO（`0004`）的 `SENSOR_VALUE_NUM` 是否会出现多位小数（决定名册 62px 列的格式化位数）。

---

#### 3. 给 A5 的信息够不够

**结论：不够，必须补齐 3 项（后端当前本机时间 `serverTime`、后端启动时间 `startedAt`、离线前未恢复气体报警 `gasBeforeOffline`），同时把第 2 题里汇总全未载入返回 `null` 改到位，A5 才能做到零误报、不依赖浏览器时钟。**

- **高 · ScreenView.java#L10-L11、ScreenProjector.java#L95-L111 · 缺少每次请求现取的 `serverTime`（后端本机时钟）**
  - **什么情况下出错**：`health[].*.okAt / failAt` 是后端本机时钟。内网电脑没有统一 NTP 时，若领导电脑时钟比 128.4 快 3 分钟，前端拿 `Date.now() - okAt` 算滞后，正常运行时会常年误报“数据滞后 3 分钟”；反之慢 5 分钟则库断 5 分钟内完全察觉不到。
  - **怎么改**：在 `ScreenView` 顶层增加 `String serverTime`（`yyyy-MM-dd HH:mm:ss`）。**不能进缓存复用旧值**：在 `ScreenProjector.project()` 命中缓存或新建返回前，通过 `v.withServerTime(DbTime.fmt(LocalDateTime.now(DbTime.ZONE)))` 现贴当前本机时间（record 浅拷贝，共享所有 List，零开销）。前端用 `serverTime - okAt` 算滞后秒数，彻底摆脱浏览器时钟偏差。
- **高 · ScreenView.java#L10-L11 · 缺少 `startedAt`（后端启动时刻），开机头 20 秒无法与“永久连不上”区分**
  - **什么情况下出错**：服务刚启动 0～20 秒内，报警全量（~2 秒）和新疆库 24 小时统计补齐（~20 秒）正在进行，此时 `loaded=false, failsInRow=0, failAt=null`。没有 `startedAt`，若采集线程异常卡住或尚未跑完，前端无法区分“刚开机 15 秒正常载入中”与“已开机 5 分钟一直未载入”。
  - **怎么改**：在 `ScreenView` 顶层增加 `String startedAt`（`ScreenProjector` 构造时记下 `LocalDateTime.now(DbTime.ZONE)` 常量）。前端用 `serverTime - startedAt` 判定开机预热窗（60 秒）。
- **中 · ScreenView.java#L23-L26、ScreenProjector.java#L159-L192 · 未透出 `MineFacts.gasBeforeOffline`（第十一轮 #10 已入快照）**
  - **什么情况下出错**：某矿发生甲烷/CO 超限后随即因停电断网离线，10 分钟后从 `ongoing` 消失；不透出该字段，A5 无法在离线矿的巡视卡和悬停框标出“离线前存在未恢复气体超限”。
  - **怎么改**：在 `ScreenView.MineRow` 新增 `List<AlarmRow> gasBeforeOffline`（在线矿或离线前无未恢复气体报警时返回 `[]`，几乎零流量，直接复用 `liveRow()` 转换）。

---

### 二、A5：数据滞后、连接中断怎么显示

#### 4. 怎么判定

**结论：采用“分部判定 + 按库合成主状态”——`realtime` 和 `alarms` 决定该库的主健康态（`loading / ok / stale / down`），`stats` 只降级影响巡视卡曲线，`reconcile` 仅在长时失效时入详情卡不惊动主屏；滞后门槛定 90 秒（或连续失败 3 次），中断门槛定 5 分钟（或未载入且报错/超时 60 秒）。**

1. **为什么按“实时 + 报警为主，统计 / 对账分离”判定**：
   - `realtime` 和 `alarms` 都是 10 秒一轮、直接决定首页全部安全数字，任一失联都必须让领导知道（否则可能实时在线但漏掉新报警，或报警在但读数冻住）。
   - `stats` 每 5 分钟一轮，开机还要补 ~20 秒，只影响巡视卡 24h 小曲线；如果把它并入库主状态，每次服务重启前 20 秒新疆片区都会假报警“连接中断”。
   - `reconcile` 每 30 分钟一轮，只是增量兜底对账，失败 1～2 次只要增量正常数据就是活的，没必要惊动领导。
2. **精确阈值（全部用后端时钟 `lag = serverTime - okAt`、`uptime = serverTime - startedAt` 计算）**：
   - **`realtime` 与 `alarms` 各自的状态**：
     - **`loading`（启动载入中）**：`!loaded && failsInRow === 0 && uptime < 60s`。
     - **`ok`（正常）**：`loaded && lag < 90s && failsInRow < 3`（吸收 1～2 次偶发查询超时或网络抖动，绝不闪屏）。
     - **`stale`（数据滞后）**：`loaded && (lag >= 90s || failsInRow >= 3) && lag < 300s`（90 秒已错过矿端至少 1 轮 60 秒上传 + 多轮 10 秒采集，温和标“滞后 X 分钟”）。
     - **`down`（连接中断）**：
       - **无数据中断 (`down-empty`)**：`!loaded && (failsInRow >= 1 || uptime >= 60s)`；
       - **冻住中断 (`down-frozen`)**：`loaded && lag >= 300s`（5 分钟 = 连续约 20～30 轮失败，远早于矿离线 10 分钟阈值，果断切“连接中断 · 停留在 HH:MM”）。
   - **单库主状态合成**：取 `realtime` 与 `alarms` 中严重度更高者（`down > stale > loading > ok`），并记录原因标签（两者都异常叫“连接中断/滞后”；仅 `alarms` 异常叫“报警数据中断/滞后”；仅 `realtime` 异常叫“实时数据中断/滞后”）。
   - **`stats`（独立降级）**：
     - `!loaded && failsInRow === 0 && uptime < 60s` → 曲线区柔和显示 `曲线载入中…`（覆盖新疆库 ~20 秒启动补数）；
     - `!loaded && (failsInRow >= 1 || uptime >= 60s)` → 曲线区显示 `曲线未载入`；
     - `loaded && lag >= 900s`（15 分钟，错过 3 轮）→ 曲线区右上角轻标 `曲线滞后 X 分`。
   - **`reconcile`（静默）**：不触发主屏任何警示；仅当 `loaded && lag >= 7200s`（2 小时）或 `failsInRow >= 4` 时，在顶栏展开的库状态详情里加一行灰色小注。
   - **前端连后端整个中断**：第 1 次失败先静默等下一轮（吸收 `deploy.sh` 换 jar 重启的 8～10 秒窗），连续失败 ≥ 2 次（≥ 10 秒）才弹出平台断连条。

---

#### 5. 用什么样子

**结论：采用“冷靛紫（`#959eff`）+ 虚线边框 / 空心圆环”的双重编码代表数据链路问题，与报警红、故障橙、矿离线实心灰彻底正交；立刻撤掉现在中间那条刺眼的红底断连提示，改为冷靛紫虚线细条。**

- **两种候选对比**：
  - **候选 1（推荐）：冷靛紫（主色 `#959eff`、浅字 `#c8cdff`、边框 `rgba(149, 158, 255, 0.6)`、深底 `rgba(18, 22, 52, 0.9)`）+ 虚线/空心几何编码**。
    - 理由：色相落在冷色区（235°），绝不侵犯报警红（352°）和故障橙（31°），同时比纯灰有明确辨识度（领导在 2～3 米外看 1920×1080 屏，一眼就能把“矿离线”和“库断连”分开），契合工业 SCADA 常用紫/靛系表示通信质量不确定（Uncertain/Comm Fail）的直觉。
  - **候选 2（备选）：冰蓝灰（`#8da8c8`）+ 虚线/斜纹**。
    - 缺点：与正常次级文案（`#8fb0d2`）和离线灰（`#78889f`）太接近，远看容易混成“离线”。
- **四种状态视觉对照表**：
  | 状态 | 颜色 | 图形 / 边框 | 飞线 | 文案 |
  |---|---|---|---|---|
  | 正常 | 冷青 `#22e4ff` | 实心发光点、无框纯名 | 实线 + 流光 | 正常 |
  | 矿离线（库通、矿停传） | 暗灰 `#5d6d86` | **实心灰点 + 实线灰牌** | 无飞线 | `离线` |
  | 库滞后（有旧数） | 原状态色降暗 + 靛紫角标 | 原标牌 + 靛紫微标，数值 `opacity: 0.65` | 淡靛紫**慢速虚线** | `滞后 X 分` |
  | 库中断（无数据 / 冻住） | 冷靛紫 `#959eff` | **空心圆环 + 虚线边框** | 淡靛紫**静态虚线**（无光点） | `中断` / `停 HH:MM` |
  | 平台服务断连（后端失联） | 冷靛紫 `#959eff` | 顶栏靛紫脉冲 + `top: 194px` 虚线细边条 | 整屏停在最后一帧 | `与平台服务连接中断 · 数据停留在 HH:MM · 每 10 秒重试` |
- **现在那条红底提示必须改**：Home.vue:84-94 的 `.error` 用了报警红背景 `rgba(255, 61, 87, 0.85)` 且 `top: 100px` 直接糊在顶部 KPI 大数字正中央！改为 `top: 194px`（KPI 副行下方、地图北侧空档，与横幅同一走廊）、高 `36px` 的冷靛紫虚线细边条（`background: rgba(18, 22, 52, 0.92)` + `border: 1px dashed rgba(149, 158, 255, 0.65)` + 左侧 `3px solid #959eff`），连上即消失。

---

#### 6. 每一处怎么标

**结论：遵循“顶栏总控 + 易误读区必标 + 其余静默”，全库正常时界面 100% 保持原样不增噪，出现滞后/中断时精准消除“把断连看成 5 矿离线 / 0 报警”的误导。**

1. **顶栏（TopBar.vue）——【必标 · 总入口】**
   - 正常：绿点 `●` + `数据更新 HH:MM:SS · 每 10 秒刷新`。
   - 开机载入中（`loading`）：青点慢闪 + `数据载入中…`；全部载入后消失。
   - 滞后 / 中断：绿点变为**靛紫空心脉冲点**，在时间后挂一枚可悬停/点击的靛紫虚线小胶囊：`新疆库中断` 或 `陕甘库滞后 3 分`（多库异常写 `2 库中断`；单矿/单库受限账号写 `数据中断` / `数据滞后 3 分`）。悬停或点击展开小卡，列出各授权库的 `实时 / 报警 / 曲线` 状态与停留时间。全部恢复 `ok` 时立刻消失、恢复绿点。
2. **顶上四个大数（KpiRow.vue）——【必标 · 核心防误读】**
   - **在线矿井**：真有 `offline` 矿才变故障橙；若仅因库中断导致有 `unknown`（无 `offline`），主数用冷靛紫（如 `6 / 11 座`），全未载入显示 `— / 11 座`。副行 `新疆 5 · 陕甘 3 · 徐州 1 · 托管 2` 中，无数据片区标靛紫 **`新疆 —`**，冻住旧数片区标靛紫 **`新疆 5*`**（悬停提示“停留在 HH:MM”）。
   - **测点在线率**：全未载入显示 `— %` + `暂无数据`；部分库未载入，主数只算已载入矿（比率不失真），副行末尾追加靛紫小字 `· 不含新疆`。
   - **当前报警**：全库报警未载入显示 **`— 条`**（靛紫）+ 副行 `报警数据连接中断`。部分库报警未载入或中断/滞后时，**已知矿有报警照常标红（绝不压红）**，副行在故障数后追加（或空间不够时替换副行尾）靛紫字 **`· 新疆未知`**（未载入）或 **`· 新疆停 HH:MM`**（滞后/中断），彻底杜绝“把 `0 条` 当全集团平安”。
   - **今日报警**：全未载入显示 `— 次`；部分库异常时，若未载入则副行隐藏失真的“较昨日”百分比并标靛紫 `不含新疆`（或保留同口径对比并标 `不含新疆`）。
3. **片区概况（RegionRows.vue）——【必标】**
   - 库 `down-empty`（无数据）：该行在线列 `—/5`（靛紫，不变橙）、在线率 `—`（不带 `%`），后两列合并展示一枚靛紫虚线徽章 `连接中断`（或 `载入中`）；载入后消失。
   - 库 `stale` / `down-frozen`（有旧数）：保留冻结数字并降暗至 `opacity: 0.62`，利用 50px 充裕行高在片区名正下方紧贴一行 11px 靛紫小字 `滞后 3 分` / `停 10:00`；恢复 `ok` 消失。
4. **近 24 小时报警曲线（TrendChart.vue）——【轻标】**
   - 全部授权库报警未载入：隐藏折线与标点，图中央显示靛紫文字 `报警数据未载入`。
   - 部分库异常：仅在 `WingTitle` 副标或图例左侧轻标靛紫小字 `不含新疆` / `新疆停 10:00`，不改曲线视觉；恢复消失。
5. **巡视卡（PatrolCard.vue）——【必标】**
   - `unknown`（无数据）：左侧 2px 竖条改靛紫虚线、右上状态写 `连接中断`（或 `载入中`），4 组数字全显示 `—`，28px 摘要行显示靛紫底 **`数据库未连接 · 暂无法获取实时与报警`**，底栏 `最后上传 —`。
   - 库滞后 / 中断有旧数：右上状态旁附小字 `滞后 3 分`，底栏把 `最后上传 X 前` 替换为靛紫 `库停于 HH:MM（滞后 X 分）`；无进行中报警时摘要行写靛紫 `数据停留在 HH:MM（滞后 X 分钟）`（有进行中报警时保留红/橙摘要不被覆盖）。
   - 矿离线且 `gasBeforeOffline.length > 0`（第十一轮 #10）：28px 摘要行升级为红边警示 **`离线前未恢复：CO超限 138ppm`**（悬停看地址）。
   - 仅 `stats` 异常：只在小曲线标题栏右侧（`峰值` 槽位）轻写 `曲线载入中…`（<60s）或靛紫 `曲线未载入` / `曲线滞后 X 分`。
6. **重点传感器在线板块（SensorBand.vue）——【轻标】**
   - 主格不塞额外标签；未载入片区数字显示靛紫 `—`（不触发 `.warn` 变橙），冻住旧数片区降为靛紫微暗。
   - 悬停各矿明细浮层中：`m.total == null` 必须显示靛紫 **`未载入`**（绝不写“未接入”）；滞后/中断矿名后注 `（滞后）` / `（中断）`，与 `（离线）` 区分。
7. **右上实时报警（AlarmFeed.vue）——【轻标】**
   - 有已知进行中报警时：大卡照常显示不加噪，仅在标题右侧计数旁附极简靛紫字 `· 1库中断`。
   - 无已知进行中报警但有库报警未载入/中断时：把原本冷青 `.calm` 替换为靛紫虚线提示 `○ 已知矿无报警 · 新疆库连接中断`（全未载入写 `○ 报警数据未载入`）。
   - **“最近恢复”区域不用标**。
8. **名册（MineRoster.vue）——【必标】**
   - `unknown`：左圆点改**空心靛紫环**，数值全 `—`，状态列写靛紫 **`中断`**（开机 60s 内写 `载入中`）；不触发 `worse` 变坏闪动。
   - 库滞后 / 中断有旧数：整行微暗 `opacity: 0.65`，状态列尾附极简靛紫角标 `滞`（不撑宽 92px 列，悬停看停留时间）。
9. **地图（MapStage.vue、MapTags.vue、MapLegend.vue）——【必标】**
   - `unknown`：空心靛紫点、无扩散波纹、无光柱亮球、静态虚线靛紫飞线、靛紫虚线边框标牌 `中断`（或 `载入中`）。
   - 库滞后 / 中断有旧数：矿点与光柱降暗 `0.55`、停扩散波纹；标牌为 `normal` 时套靛紫虚线细框 `滞后`，为 `alarm/fault` 时保留红/橙牌；飞线切淡靛紫虚线（滞后慢走、中断静止）。
   - 图例：仅当存在任意 `stale`/`down` 库时，动态在末尾增显第 6 项 `○ 数据滞后/中断`；全恢复后自动收起。
10. **悬停提示（MapTip.vue）与报警浮框（AlarmPopover.vue）**
    - `MapTip`：必标——`unknown` 显示连接中断与 `—`，有旧数但滞后/中断时底行改为 `停留在 HH:MM（滞后 X 分）`，离线且有 `gasBeforeOffline` 时优先提示。
    - `AlarmPopover`：**行内不用标**，仅在有库中断时于底栏 `footText` 末尾轻加一句 `（不含中断库）`。

---

#### 7. 库恢复的那一刻

**结论：核心原则是“中断期间保持快照和前端 `seen/snoozed` 冻结不清空 + 按库建立首次载入基线 + 恢复时对仍在进行中的真新气体报警合并为单次按危险度播报”，既杜绝假报警风暴，又绝不漏掉井下正在发生的真实危险。**

1. **三类报警分别怎么落位**：
   - **中断期间开始且已结束的**：`ongoing = false`，静默补入“最近恢复”，**不弹横幅、不发声**（现有 `useAlarmMoment`/`useAlarmSound` 过滤 `ongoing` 天然满足）。
   - **中断前已在报、恢复后仍在报的**：因为后端快照在断连期间保留了旧 `ongoing`，**前端在库中断期间严禁清空 `alarms`、严禁重置 `seen` 和 `snoozed`**；恢复后同 `id`（`测点|类型|开始时间`）直接命中 `seen`，**不重复弹横幅、不重触发连响**（已到 3 分钟提醒周期或读数恶化的照正常规则走）。
   - **中断期间新开始、恢复此刻仍在进行的甲烷/CO 报警（`001`/`002`/`003`）**：这是井下此刻正在发生的真险情，**必须弹横幅、必须响声**，但通过以下 3 条控住节奏：
2. **防“同时响好几条”的具体机制**：
   - **① 按库建立基线（修掉刚开页/首次载入误炸 Bug）**：把 `useAlarmMoment` 和 `useAlarmSound` 的单一 `first` 改成按库追踪 `baselinedDbs`（看 `health[].alarms.loaded`）。某库**首次**从 `loaded: false → true` 时，其已持续超过 2 分钟的存量气体报警只记入 `seen`（交给正常 3 分钟定时提醒在入场后念 1 遍，不连响 2 遍也不炸横幅）；开始不到 2 分钟的真新报警才照常触发。
   - **② 同轮多条合并择一 + 最多念 3 条**：单库恢复那一轮同时带回多条新进行中气体报警时，`useAlarmMoment` 按**危险度排序**（甲烷 `001/002` > CO `001/002` > 甲烷 `003` > CO `003`，同级按超限倍数）只把最危险的 1 条推上横幅，其余收进胶囊 `另有 N 处`；`useAlarmSound` 本轮只触发 1 次播报，最多念前 3 条 + `另有 N 处`。
   - **③ 多库错峰恢复不连炸**：若某库刚从 `down` 恢复并在 30 秒内另一库也从 `down` 恢复带来新气体报警，前端识别该批来自“恢复库”（`prevHealth === 'down' && curHealth === 'ok'`），横幅走 `RELAY_MS`（15 秒内进胶囊、15～60 秒轻呼吸），声音只追加**单次 `announce()`** 而不再触发 2 遍 `burst()`，且借助现有 `busy` 队列等上一句念完再开口，绝不打断或叠音。

---

### 三、A6 清单

#### 8. 前端换成真接口要改的

**结论：除 docs/首页接口字段.md 已列项外，逐文件核查出 12 处会在真接口下直接崩溃、误导显示或错播语音的具体缺陷（其中 5 处高危：未定义 `STATUS.unknown` 直接白屏崩、`MineRoster` 把 `unknown` 显示成“正常”、`ago(null)` 显 `NaN天前`、`AlarmMoment`/`voiceText` 把 `002`/`003` 谎报成“超限”、`MineRoster`/`SensorBand` 暴露未授权片区标题）。**

- **高 · dict.js#L4-L9、MapStage.vue#L68、MapStage3D.vue#L389、MapTip.vue#L9 · `STATUS` 无 `unknown`，任一库未载入直接抛 TypeError 崩溃**
  - **什么情况下出错**：开机头 2 秒报警未载入或任一库启动连不上，后端返回 `mine.status = "unknown"`，`STATUS['unknown'].color` / `.name` 抛出未捕获异常，地图整层白屏、悬停报错。
  - **怎么改**：`dict.js` 的 `STATUS` 补 `unknown: { name: '连接中断', color: '#959eff' }`；三处取色/取名加 `|| STATUS.unknown` 兜底；`MapLegend.vue:11` 平时过滤掉 `unknown`，只在有异常库时展示；`MapStage.vue:122,138` 及 3D 版把 `unknown` 移出正常飞线与光圈扩散；`MapTags.vue:83-89` 补 `TONE.unknown` 和 `BADGE.unknown`。
- **高 · MineRoster.vue#L66-L71、PatrolCard.vue#L42-L45、LayoutA.vue#L116 · 把 `unknown` / `null` 误显示成“正常”和“当前无进行中报警”**
  - **什么情况下出错**：新疆库断连未载入，5 座矿 `status = "unknown"`、`alarmNow = null`：`MineRoster` 的 `stText` 落入 `return '正常'` 且圆点发青光；`PatrolCard` 摘要行落入 `v-else` 显示 `当前无进行中报警 · 今日报警  次`、左侧光条发青光、右上状态空着；全库报警未载入时 `LayoutA` 右上副标显示 `当前无进行中的报警`。
  - **怎么改**：`MineRoster.stText` 和 CSS 补 `unknown`（空心靛紫点 + `中断`）；`PatrolCard` 补 `stText.unknown`、`.card.unknown` 虚线靛紫条和 `unknown` 摘要分支；`LayoutA.liveSub` 遇 `k.alarmNow == null` 显示 `报警数据未载入`。
- **高 · dict.js#L27-L28、AlarmMoment.vue#L9-L16、#L40、voiceText.js#L6、#L38-L40 · 未认 `a.gas`、漏掉 `002`/`003`、横幅与语音把断电/馈电异常错报成“超限”**
  - **什么情况下出错**：① 除玉华外的矿若出现 `0044`（氨气）超限，或管道测点超限，前端 `GAS_SENSOR` 会误响甲烷全屏报警；② 真实库近 30 天有 14 次甲烷 `003` 馈电异常，现在不响；即使放开 `002`/`003`，`AlarmMoment.vue:9` 写死 `{{ gasName }}超限`、`voiceText.js:38` 写死 `${gasWord(ch4)}超限`，会公然把馈电异常播报成“甲烷超限”！且 `003` 的 `value` 为 `null`、`alarmValue` 可能为 `null/0`，横幅会渲染出孤立的 `%` 和 `报警值 %`。
  - **怎么改**：
    - `dict.js` 新增 `gasOf(a)`（优先 `a.gas`，仅 `undefined` 时回退 `GAS_SENSOR`）和 `isGasAlert(a)`（`['001','002','003'].includes(a.type) && !!gasOf(a)`）；
    - `AlarmMoment.vue`：`gasName` 改用 `gasOf(a)`，小标改为 `{{ gasName }}{{ alarm.typeName }}`（伴生 `002` 时显示 `超限·断电`），`val` 加 `v-if="alarm.value != null"`，`lim` 加 `v-if="alarm.alarmValue > 0"`，胶囊文案改 `另有 N 矿报警`；
    - `voiceText.js`：`isCh4` 优先认 `a.gas`；`placeLine` / `genericLine` 增加可选参数 `typeName = '超限'`（**默认 `'超限'` 不破坏 `build-list.mjs` 和现有 v1 语音包**）；`type !== '001'` 时传入 `a.typeName`（因 v1 无断电/馈电异常录音，**禁止回退到“超限”通用句**，`playPack` 缺段后自动整句退回本机语音 `sayText` 准确念出“甲烷断电/甲烷馈电异常”）；`rank()` 改为 `(甲烷 001/002) > (CO 001/002) > (甲烷 003) > (CO 003)` 再按超限倍数排序。
- **高 · useAlarmMoment.js#L17、#L61-L70、useAlarmSound.js#L24、#L110-L113 · 防抖键不含类型会吞掉升级报警 + 开机 `first` 基线被未载入库提前消耗**
  - **什么情况下出错**：① 某甲烷测点 2 分钟前报了 `003`（馈电异常）结束，接着发生真实 `001` 超限，因 `keyOf` 仅用 `mineCode|address`，被 10 分钟防抖直接静默吞掉；② 开机首包返回时新疆库报警全量尚未完成，`first` 就变成 `false`，2 秒后载入完时把新疆本来就开着的存量气体报警全当成“刚发生”弹横幅连响 2 遍；③ 同轮来多条报警时 `useAlarmMoment.js:70` 只按 `start` 排序，会让晚 1 秒的 CO 压过甲烷。
  - **怎么改**：`keyOf` 改为 `${a.id.split('|')[0]}|${a.type}`（兼容无 `|` 的演示 id 时用 `${a.mineCode}|${a.address}|${a.type}`）；用 `baselinedDbs`（按 `health[].alarms.loaded`）替换全局 `first`；`useAlarmMoment.js:70` 改用 `voiceText.js` 的 `rank(loud)[0]` 挑横幅主条。
- **高 · format.js#L6-L12、PatrolCard.vue#L10、#L51、#L89、MapTip.vue#L10-L22、RegionRows.vue#L12-L16、KpiRow.vue#L5-L56、CountUp.vue#L11-L47、SensorBand.vue#L22-L26 · `null` 数值导致 `NaN天前`、`报警值 null%`、`—%`、`/ `、“未接入”误标与假橙色**
  - **什么情况下出错**：
    1. `mine.lastTime === null` → `ago(null)` 算出 `NaN` 落入最后一行，渲染 **`最后上传 NaN天前`**；
    2. `mine.ch4At.alarm === null` → `PatrolCard.vue:89` 渲染 **`报警值 null%`**；
    3. `sensors/sensorsOnline/alarmNow/faultNow/alarmToday/faultToday === null` → `PatrolCard` 渲染 `/ `、`报警  故障 `、`今日报警  次`；`MapTip` 把 `faultToday` 用 `?? 0` 强行变成 `0`；`RegionRows` 渲染 `—%` 并因 `null < 5` 标故障橙；`CountUp` 把 `null` 滚成 `0`；`SensorBand` 弹窗把 `m.total === null` 显示成 **`未接入`**！
  - **怎么改**：`format.js:7` 增加 `if (!Number.isFinite(ts)) return '—'`；`CountUp.vue` 支持 `value == null` 显示 `—`；所有组件对 `null` 统一用 `?? '—'` 并跳过单位/斜杠；`PatrolCard.vue:89` 对 `g.alarm > 0` 才拼 `· 报警值 ...`；`SensorBand.vue:24-25` 区分 `m.total == null`（`未载入`）和 `m.total === 0`（`未接入`）；`PatrolCard`/`MapTip` 的“最后上传 X 前”改用该矿所在库的 `health.dataTime` 减 `mine.lastTime`。
- **中 · MineRoster.vue#L35、SensorBand.vue#L43-L46 · 单矿/片区账号会显示写死的全部 4 个片区空标题**
  - **什么情况下出错**：后端只返回张双楼（徐州片区），但两个组件都直接遍历写死的 `REGIONS` 全量对象且未过滤空组，名册和传感器弹窗里仍露出“新疆片区 / 陕甘片区 / 托管矿井”三个空标题。
  - **怎么改**：两处 `groups` 均加 `.filter((g) => g.mines.length > 0)`（或直接按后端返回的 `regions` 渲染）。
- **中 · PatrolCard.vue#L151、#L162、TrendChart.vue#L28-L72 · 曲线含 `null` 时孤立点隐身与 `TrendChart` 空点报错**
  - **什么情况下出错**：① `PatrolCard` 曲线 `showSymbol: false`，当某小时前后均为 `null`（如刚恢复只有当前小时有值 `[null,...,0.12]`），孤立非空点连不成线段会完全隐身看不见；且 162 行 `watch` 键未含 `curve.value.co`；② `TrendChart` 在全库报警未载入（`alarm === null`）时 `markPoint` 和 `tooltip` 显示 `null`。
  - **怎么改**：`PatrolCard` 把相邻两端都是 `null` 的孤立点单独设 `{ value: v, showSymbol: true, symbolSize: 4 }`（其余仍不画点保持干净），162 行依赖补 `curve.value.co`；`TrendChart` 判空保护 `markPoint` 并在全 `null` 时显示“报警数据未载入”。
- **中 · AlarmFeed.vue#L11、#L75、AlarmPopover.vue#L19、#L145 · `companions` 未展示、持续时长未校准库时钟、浮框红标写死“气体超限”**
  - **什么情况下出错**：① 同时超限+断电（`companions: ["002"]`）卡片只显示“超限”，看不到已断电；② 浏览器时钟慢于库时钟时，新报警前几分钟一直卡在“已持续 0秒”；③ 浮框新来 `002`/`003` 时红标写着“气体超限”。
  - **怎么改**：有 `companions` 时在类型标展示（如 `超限·断电`）；用 `serverTime` 或该矿库 `dataTime` 与收包时刻的偏移校准 `liveSeconds`；浮框红标改为 `气体报警`。
- **中 · api/index.js#L6、Home.vue#L35-L51、mock/screen.js#L280-L501 · 运行时 `?mock=1` 开关未接、轮询防重入、演示数据与真接口字段漂移**
  - **什么情况下出错**：目前 `USE_MOCK` 是编译期常量，无法在正式 jar 中用 `?mock=1` 切回演示数据；`mock/screen.js` 仍带着真接口已删的 `ch4Max/coMax/alarm30d/sensorMix`，却缺真接口新增的 `serverTime/startedAt/health/db/gas/companions`，且已结束截 40 条未先排掉标校 `007`。
  - **怎么改**：`api/index.js` 把 `USE_MOCK` 改为运行时判断（`new URLSearchParams(location.search).get('mock') === '1'` 或开发无后端兜底，正式打包默认走真接口）；`Home.vue` 轮询加 `inFlight` 防重入与 `visibilitychange` 切回前台立即刷新；`mock/screen.js` 同步补 `serverTime`、`startedAt`、`health`（支持 `?health=xj:down,sg:stale:180` 方便 A5 验收截图）、`mines[].db`、`mines[].gasBeforeOffline`、`alarms[].gas`（`'ch4'|'co'|null`）、`alarms[].companions`，删 `ch4Max/coMax/alarm30d/sensorMix`，已结束先排 `007` 再截 40 条；`config/mines.js:39` `OFFLINE_SECONDS` 同步改 `600`。
- **低 · LayoutA.vue#L218-L231、SensorBand.vue#L40 · 单矿账号无意义重跑巡视进度条 + 悬停说明文案过时**
  - **什么情况下出错**：只看 1 座矿的账号，巡视卡仍写 `自动巡视 1/1` 且每 12 秒重复跑满进度条；`SensorBand` 悬停规则仍写“（接真实数据后再排除断线、故障的）”。
  - **怎么改**：`mines.length <= 1` 时停止自动巡视计时和进度条、隐藏切换按钮；更新 `SensorBand.RULE` 去掉括号内“接真实数据后再”。

---

#### 9. 改动清单（P0 / P1 / P2）

##### P0（A6 上线前必须改）

1. **ScreenView.java + ScreenProjector.java**：顶层新增现取不进缓存的 `serverTime` 和常量 `startedAt`；`MineRow` 透出 `gasBeforeOffline`；`Kpi`/`RegionRow`/`KindRow`/`KindRegion`/`HourRow` 改用 `Integer`，全来源未载入返回 `null` 而非 `0`。
2. **ScreenProjector.java**：`onlineStatus` 改为只看 `realtimeLoaded && !offline`（报警未载入不扣在线矿）；缓存换代加 `isNewer` 单调校验防止旧线程倒灌覆盖；修 `coTrendAlarm` 在 `events == null` 或 `alarmValue <= 0` 时的回退；SensorTypes.java 的 `unit()` 传入 `e.gas()` 兜底玉华 `0044` 单位。
3. **dict.js + MapStage.vue + MapStage3D.vue + MapTags.vue + MapTip.vue + MapLegend.vue**：`STATUS` 补 `unknown`（冷靛紫 `#959eff`）及兜底，防地图/悬停抛 TypeError，实现 A5 地图空心点/虚线牌/虚线飞线与动态图例。
4. **dict.js + AlarmMoment.vue + voiceText.js + AlarmPopover.vue**：新增 `gasOf`/`isGasAlert` 优先认后端 `a.gas` 并纳入 `002`/`003`；横幅和语音按真实 `typeName` 展示和播报（`002`/`003` 不回退“超限”通用句、缺语音包自动退本机语音，横幅对 `value`/`alarmValue` 判空），优化 `rank()` 排序。
5. **useAlarmMoment.js + useAlarmSound.js**：`keyOf` 纳入报警类型防不同类型互吞；`first` 改为按库追踪 `baselinedDbs` 防开机/首载误炸；实现库恢复合并择一（按 `rank` 选横幅）与错峰恢复防连炸；库断期间保持 `seen/snoozed` 不清空。
6. **format.js + CountUp.vue + KpiRow.vue + RegionRows.vue + PatrolCard.vue + MineRoster.vue + SensorBand.vue + TrendChart.vue + AlarmFeed.vue + LayoutA.vue**：全面修复 `null`/`unknown` 显示（`NaN天前`、`报警值 null%`、`—%`、名册把 `unknown` 显“正常”、传感器弹窗把未载入显“未接入”、曲线孤立点隐身），落地 A5 全屏滞后/中断视觉标注及 `gasBeforeOffline` 警示；“最后上传”改用本库 `dataTime - lastTime`，“已持续”用库时钟偏移校准；显示 `companions`（如 `超限·断电`）。
7. **Home.vue + TopBar.vue + api/index.js + mock/screen.js**：去掉中间红底条、改为顶栏靛紫脉冲 + `top: 194px` 冷靛紫虚线断连条（连续失败 ≥2 次出现）+ 顶栏库健康胶囊与详情卡；`USE_MOCK` 改为运行时 `?mock=1` 切换，默认走真接口；轮询加防重入与切回前台即刷；同步更新 `mock/screen.js` 字段（补 `serverTime/startedAt/health/db/gas/companions/gasBeforeOffline`，删废弃字段，过滤 `007`，支持 `?health=` 模拟）。

##### P1（正式开矿上账号前改）

8. **MineRoster.vue + SensorBand.vue + LayoutA.vue + TopBar.vue**：名册和传感器弹窗过滤掉 `mines.length === 0` 的空片区；单矿账号停用无意义的巡视进度条；单矿/单库受限账号的顶栏异常提示不直接露物理库名“陕甘库”。
9. **ScreenApiTest.java**：补齐 `ADMIN`/`AUDITOR` 403、`/api/screen` 不刷 `LAST_ACTIVE`、同测试内 `xkjt`/`zhang`/`xinan` 跨号缓存隔离、单矿及同片区部分矿账号的汇总数值断言。
10. **（按查库结果决定）** 若确认 `003`（甲烷/CO 馈电异常）在实时场景需要显示此刻浓度，在 ScreenProjector.java#L357 为进行中 `e.gas() != null` 的 `003` 透出实时读数（并在前端标注“当前浓度”）；如查出 CO 存在小数，在 MineRoster.vue#L18 格式化小数位。

##### P2（以后再说）

11. **SnapshotBuilder.java#L158**：`recent` 保留条件补上“结束时间在 `eventHours` 内”，让持续超过 52 小时后刚刚恢复的长故障也能出现在“最近恢复”。
12. **ScreenProjector.java#L167 / AlarmTally.java#L57**：未来若有矿开始上报 `009/010` 预警，再统一 `alarmNow`、`alarmToday`、`trend24h` 对 `WARN` 档的归类与黄色视觉。
13. **离线语音包补录**：后续在 HP战99 补录“哈密能源 / 红山能源”新矿名句子时，一并补录甲烷/CO 的“断电”“馈电异常”通用句与位置句，届时无需改前端代码即可从本机语音自动无缝切回语音包。

（原文里的文件链接是 Gemini 本机的绝对路径，存档时只留了"文件名#行号"。）

## Claude 核对（12-11 01:15，看代码 + 只读查库）

- **前端那几条"会崩、会显示错"，全部属实**：`MapStage.vue:68`、`MapStage3D.vue:389` 的 `STATUS[s].color`、`MapTip.vue:9` 的 `STATUS[mine.status].name` 遇 `unknown` 会抛错；`MineRoster` 的 `stText` 对 `unknown` 落到"正常"；`format.js` 的 `ago(null)` 得 `NaN`、显示"NaN天前"；`useAlarmMoment` / `useAlarmSound` 的防抖键是 `矿|位置`、不含报警类型；名册按写死的 4 个片区画组标题，单矿账号会看到 3 个空标题；演示数据的 `OFFLINE_SECONDS` 还是 300（后端是 10 分钟）
- **后端两处"高"属实**：`sum()` / `kindSum()` 全是 `null` 时得 0（片区、传感器板块、`kpi`、`trend24h` 会把"没取到"显示成 0）；`onlineStatus` 排除了 `unknown`，报警没载入、实时好的矿被算成不在线（片区出现"在线 0/3、测点在线率 100%"）。是 Claude 漏的
- **缓存"倒灌"**：竞态存在，但影响比 Gemini 说的小——每个请求只用和自己读到的那组版本一样的缓存，**新请求不会拿到旧数**，只是那一下缓存被换回旧版本、下一个请求再换回来（多算几次）。改法便宜，照改（降为低）
- **轮询不续命**：已有测试 `AuthFlowTests.轮询不算在用_30分钟没操作就退` 测的是 `/api/auth/state`，没测 `/api/screen`，属实
- **需要查库的三条（12-11 01:14 查）**：
  1. 库时钟：新疆库 = 128.4 本机，比陕甘、托管库、Mac 慢约 9 秒；都是秒级，`commonNow` 取最晚的没问题
  2. 井下甲烷 / CO 的馈电异常 003 近 30 天 13 条（全在新疆库，0043 有 10 条、0001 有 3 条），`MAX_VALUE` **全是 0**——没有意义，已结束的 003 不给读数是对的；进行中的气体报警给此刻读数有用
  3. CO（0004）此刻读数没有小数（三个库 590 个测点）；井下环境甲烷 / CO 测点**没有报警值填 0 的**（Gemini 说的"改版计划已证实"指的是管道测点和别的类型）——`coTrendAlarm` 的 ≤0 保护眼下碰不到，加上无妨
- 52 小时以上的报警刚恢复进不了"最近恢复"：属实（`SnapshotBuilder` 里 `recent` 只看开始时间），改一行

## Claude 事先的看法（12-11 01:10 写，问 Gemini 之前；原放在仓库外）

### 一、A4 自查（我自己能看出的）

1. **页面算"滞后多久"缺一个"现在"**（中）。`health` 里 `okAt` / `failAt` 是后端本机时钟，页面没有后端本机的"现在"。库连不上时采集器每 10 秒照样发新快照（`failAt`、`failsInRow` 会更新），所以"滞后 = failAt − okAt"大多能算；但采集线程卡死、或者三个库都不变时，缓存一直不变，页面看不出来。**建议：顶层加 `serverTime`（每次请求现取，不进缓存）**，页面用 `serverTime − okAt` 算滞后。
2. **"同一个现在"取各库库时钟里最晚的**（低～中）。某个库的时钟要是快了几分钟，会把三个库的"今天"边界一起提前。库的时钟和本机基本一致（查过），先不改；可以加一条：某库时钟和后端本机差超过 2 分钟就不参与取最晚、记日志。P2。
3. **已结束的合并只看"同一测点同一开始时间"，进行中的看"10 分钟内"**（低）。两处标准不一样：先后差几秒报的超限 + 断电，进行中是一条，恢复后变成两条。计数口径是"测点 + 开始时间"，列表跟计数一致也说得通。倾向不改，P2。
4. **报警没载入、实时有时矿状态是 `unknown`**（低）。实时表的 `WARN_STATUS` 其实知道有没有报警，可以退一步用它；但用户定过"两张表对上才算进行中"，单看 `WARN_STATUS` 会把卡住的 007 之类算进去。保持 `unknown`。
5. **"在线矿井"不含 `unknown`**（中，A5 的事）。库断了，顶上会显示"6 / 11 座"，看起来像 5 个矿离线。要在 A5 里标明"5 座数据中断"。
6. 按矿过滤、缓存键、快照不出包：自己没看出漏洞。单矿账号能看到自己那个库的名字（"陕甘库"）和状态，不算泄漏。
7. 返回 37KB、压缩 4KB、2～9 毫秒，不用 ETag。

### 二、A5 的样子（我的选择）

**原则**：红、橙只留给安全报警和设备故障；"数据有问题"是系统自己的事，用一种中性、但一眼能看出"这里的数不可信"的样子。分清三种：**矿离线**（矿上停传，已有：实心灰 + "离线"）、**某个库连不上 / 滞后**（新的）、**后端整个连不上**（已有：页面中间红底条，要改）。不出声音。

**判定**（按库，页面算）：实时 `serverTime − okAt` ≤ 60 秒正常；60 秒～10 分钟"**滞后 X 分钟**"；超过 10 分钟或一次都没成功过"**连接中断**"（写"数据停在 HH:MM"）。报警单独坏了（实时好）：只在实时报警区标"报警数据滞后"；统计单独坏了：只在巡视卡曲线标一句。

**样子（甲，推荐）**："数据"类问题统一用 **灰白虚线框 + 断链小图标 + 文字**（颜色和离线的灰相近但用虚线、带图标，和"离线"的实心灰区分开）。（乙）琥珀黄小标签——和故障橙太近，不选。

**各处**：
1. 顶栏"数据更新"：小圆点平时绿；有库滞后 / 中断时换成断链图标 + "新疆库中断"（几个库都有问题写"2 个库中断"），悬停列出三个库各自的状态和停在几点。**后端整个连不上也放这里**（"和服务器的连接中断 · 数据停在 HH:MM:SS"），去掉页面中间那条红底条
2. 顶上四个大数：数照样显示（只加取到了的），下面小字加一行"不含新疆库 5 座（中断）"；"在线矿井 6 / 11"后面写"5 座数据中断"，不让人以为是离线
3. 片区概况：受影响的片区整行变灰，右边一个虚线小标签"中断"/"滞后 3 分"；`null` 的数显示"—"
4. 名册：受影响的矿状态列写"中断"/"滞后"（虚线小标签），数字"—"或变灰；排序和离线放一起
5. 地图：受影响的矿点变空心灰，标牌用虚线框 + "数据中断"，飞线变暗
6. 巡视卡：状态写"数据中断"；"最后上传 X 前"换成"数据停在 HH:MM（X 分钟前）· 连不上新疆库"
7. 实时报警：受影响的库在列表最上面一行灰字"新疆库 5 座矿的报警数据中断（停在 HH:MM），这几座矿的报警可能没显示"——"进行中 0"不能被看成"没报警"
8. 传感器在线板块：受影响片区的数变灰；`null` 的写"—"
9. 报警时刻、声音：不为数据问题响；库恢复时，中断期间开始、现在还在进行的甲烷 / CO 报警照常触发（前端本来按"新出现的 id"触发，恢复后会一起冒出来——要防一下"恢复那一刻一起弹好几条"，按开始时间超过 10 分钟的不弹横幅只进列表）

### 三、A6 清单（`docs/首页接口字段.md` 末尾之外我想到的）

- 换成运行时开关：默认真接口，`?mock=1` 用演示数据（现在是打包时的 `VITE_USE_MOCK`）
- `CountUp`、ECharts 遇 `null`：数字显示"—"，曲线断开（`connectNulls: false`）
- `dict.js` 的 `STATUS` 加 `unknown`；`MineRoster` 的 `RANK`、`MapTags` 的颜色和标牌、`MapTip`、`PatrolCard` 的 `stText` 都要有
- 报警时刻横幅写死了"{{gasName}}超限"：断电、馈电异常也出时要按 `typeName` 写；语音没有"断电""馈电异常"句子，先念每矿通用句或本机语音
- `isGasOver` → 改名 `isGasAlarm`：`gas` 不为空且类型是 001 / 002 / 003
- 演示数据补 `gas`（字符串）、`companions`、`db`、`health`、`serverTime`，和真接口一个样
- 刚打开页面、库还在补统计时（新疆库约 20 秒），曲线是 24 个 `null`：巡视卡写"曲线载入中"而不是一条平线

## 逐条对照（Gemini 说的 × Claude 事先的看法 × 核对）

"一致"= 两边说法相同，或 Claude 事先没想到、核对后属实（直接照做）；"不一致"= 要用户定。

| # | 事 | Gemini | Claude 事先 | 核对 / 结论 |
|---|---|---|---|---|
| 1 | 缓存换代并发 | 中：加 `isNewer`，旧的不回写 | 没看出 | 属实但只是多算几次、新请求不会拿到旧数（降为低）。**照做** |
| 2 | `ScreenApiTest` 缺口 | 中：管理员 / 审计员 403、`/api/screen` 不续命、同一测试里换账号看缓存不串、数值断言、同片区部分矿 | 没想到 | 属实。**照做**（P1 提前做，便宜） |
| 3 | 单矿账号看到库名"陕甘库" | 低：前端受限账号不显示库名 | 不算泄漏 | **一致**；页面措辞照 Gemini |
| 4 | 汇总全没取到时是 0 | **高**：计数改 `Integer`，全 `null` 才给 `null` | 没想到 | 属实（Claude 漏了）。**照做** |
| 5 | 报警没载入把在线矿扣掉 | **高**：在线只看实时 | 只想到状态写 `unknown` | 属实。**照做** |
| 6 | "最后上传 X 前"的算法 | 中：用本矿所在库的 `dataTime − lastTime` | 接口字段文档写的 `updateTime − lastTime` | Gemini 对（单库断时会算错）。**照 Gemini** |
| 7 | 馈电异常没有读数；玉华 0044 单位 | 中：进行中的气体 003 给此刻读数；单位按 `gas` 补 | — | 查库：气体 003 的 `MAX_VALUE` 全是 0。**合并做法**：进行中的气体报警（不论类型）给此刻读数，已结束的 003 照旧不给；单位按 `gas` 补 `%CH4` / `ppm` |
| 8 | `coTrendAlarm` 回退 | 中 | — | 查库没有报警值 ≤0 的环境测点，眼下碰不到；**照做**（低） |
| 9 | 预警口径、52 小时以上的长报警恢复后不进"最近恢复" | 低：预警留着；长报警补一行 | — | 属实。长报警**照做**（一行）；预警等有了再说 |
| 10 | 查库三条 | 库时钟差、003 的 `MAX_VALUE`、CO 小数 | — | 已查，见"核对"。都不影响现在的做法 |
| 11 | `serverTime` | 高：每次请求现贴，不进缓存 | 第 1 条同 | **一致** |
| 12 | `startedAt` | 高：区分"刚开机载入中"和"一直没载入" | 没想到 | 合理。**照做** |
| 13 | `gasBeforeOffline` 给页面 | 中 | A3 时说"A5 定样子再给" | **一致**（现在就是 A5） |
| 14 | 怎么判定 | 实时、报警定库的状态，统计只管曲线、对账不惊动主屏；滞后 90 秒或连续失败 3 次，中断 5 分钟或开机 60 秒还没载入 | 按库；60 秒 / 10 分钟 | 方向一致，阈值照 Gemini（中断 5 分钟早于矿离线 10 分钟，更合理；90 秒吸收抖动） |
| 15 | **数据问题用什么颜色** | **冷靛紫 `#959eff` + 空心圆环 + 虚线**（灰色和离线太近，远看分不清） | 灰白虚线 + 断链图标 | **不一致，问用户**。做了对比图 `docs/第十二轮材料/数据中断-两种颜色.png`：灰色虚线在名册里和离线那行很难分开。Claude 改为推荐靛紫 |
| 16 | 后端整个连不上的提示 | 去掉红底条；顶栏变靛紫 + KPI 下方一条靛紫虚线细条，连续失败 2 次才出 | 去掉红底条，放顶栏 | **一致**（去红色）；位置照 Gemini（只在整个后端断时出，多一条更醒目） |
| 17 | 每处怎么标 | 顶栏总入口、四个大数、片区、名册、地图、巡视卡必标；曲线、传感器板块、实时报警轻标；"最近恢复"、浮框行内不标；图例有问题时才多一项 | 大体相同 | **一致**，细节照 Gemini（更全） |
| 18 | 库恢复那一刻 | 中断期间开始、此刻还在进行的气体报警**必须弹、必须响**，但合成一次：按危险度挑一条上横幅、语音最多念 3 条；按库建"首次载入基线"（首次载入时开始超过 2 分钟的只记下、不弹） | 开始超过 10 分钟的不弹横幅、只进列表 | Claude 原想法会漏掉"断网期间开始、此刻还在超限"的真险情，Gemini 的更安全。**照 Gemini**（告诉用户） |
| 19 | `STATUS` 没有 `unknown` 会抛错 | 高 | 第三部分同 | **一致**，属实 |
| 20 | 名册、巡视卡把 `unknown` 显示成正常 | 高 | 同 | **一致**，属实 |
| 21 | 断电 / 馈电异常的横幅、语音写死"超限" | 高：按 `typeName`；缺录音时退回本机语音念全句，不念"超限"通用句 | 同（Claude 原说缺句子先念通用句） | **一致**；缺录音照 Gemini 退本机语音（通用句里有"超限"二字，会念错） |
| 22 | 防抖键不含报警类型；开机基线被没载入的库提前用掉；同一轮按开始时间挑横幅 | 高 | 没想到 | 属实。**照做** |
| 23 | `null` 显示（"NaN天前"、"报警值 null%"、"未接入"、`null < 5` 变橙） | 高 | 部分想到 | 属实。**照做** |
| 24 | 单矿账号看到空片区标题；只看一个矿时巡视进度条 | 中、低（P1） | — | 属实。**照做**（P1，顺手） |
| 25 | 曲线孤立点看不见 | 中 | 想到"曲线载入中" | 属实。**照做** |
| 26 | `companions` 显示、"已持续"用库时钟校准、浮框红标 | 中 | — | **照做** |
| 27 | `?mock=1` 运行时开关、轮询防重入、切回前台立即刷新、演示数据同步 | 中 | 同（部分） | **一致**，照做 |
| 28 | P0 / P1 / P2 | 见原文 | — | 照 Gemini 分档；P1 里后端便宜的（测试补齐、长报警）和 A4 一起改 |

**不一致只有 1 处要用户定：#15（数据问题用什么颜色）。** #18 是 Claude 的想法不对、照 Gemini，告诉用户。

## 用户的决定

- **#15（12-11 01:25 用户定）：用靛紫**——数据滞后 / 中断用冷靛紫 `#959eff`（浅字 `#c8cdff`、边框 `rgba(149, 158, 255, 0.6)`、深底 `rgba(18, 22, 52, 0.9)`）+ 空心圆环 + 虚线，照 Gemini 第 5 题
- 其余 27 条：一致的照做；#18（库恢复那一刻）Claude 原想法不对、照 Gemini，已告诉用户

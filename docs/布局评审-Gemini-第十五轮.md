# 第十五轮评审：部署前审"实时值判出的报警也算"3.1～3.12 的代码（Gemini 回复存档）

提问见 `docs/评审-第十五轮-提问.md`。用户 12-12 00:13（Mac 时间，美西；下面都是）把回复贴回来。下面依次是：Gemini 原文（去掉了开头读文件的记录，指向本机文件的链接改成纯文件名和行号）、Claude 核对、Claude 事先看到的（Gemini 回复前写的，原放在仓库外）、逐条对照、用户的决定、要用户定的。

## Gemini 原文

已逐行通读 `docs/改版计划.md`（3.1～3.12）、`docs/布局评审-Gemini-第十四轮.md`、`docs/首页接口字段.md` 以及全部指定的后端源码、309 个测试对应的测试类与前端代码，未修改或新建任何文件。以下按 11 个问题给出第十五轮部署前评审结论（每处问题均已核对代码行号与现有测试，不重复已覆盖用例）。

---

### 1. 实时判定器的状态机（`RealtimeDetector`）

**结论：查出 4 个高危、2 个中危、1 个低危问题，覆盖 `resume` 跨方向/已合并复活、矿时钟快 >90 秒倒挂、`event_uid` 碰撞覆写、`restored` 误合旧短报警、测点改属性永久卡死与 `WARN_STATUS` 盲区；修复前不可上线。**

- **高 · RealtimeDetector.java:387-390（联动 L358-373、L468-475）· 问题：`resume()` 既未检查方向 `d.dir == dir`，也未检查 `d.unmatched()`，导致两个严重缺陷：① 跨方向复活引发每 10 秒 `ACTIVE`/`ENDED` 死循环震荡、`repeat` 狂涨；② 已对上矿上记录（`MERGED`）的报警 3 分钟内再次超限时被复活却仍挂 `MERGED`，吞掉真报警。**
  - **什么次序的数据会触发**：
    - 方向切换：模拟量测点先靠状态位触发 `Dir.STATUS`（读数正常、状态位 1 连续 2 次）→ 状态位清零 `VALUE_RECOVERED`（`d.dir = STATUS`）→ 3 分钟内读数真超限但状态位仍 0（`dir = HIGH`）。本轮 L387 命中 `resume(d, s)` 把 `d` 复活但 `d.dir` 仍是 `STATUS`；10 秒后下一轮（还是同一帧读数）进 L370 `case STATUS: if (bits == 0) close(...)` 立刻关闭；再 10 秒又 `resume`，每 20 秒震荡一次、`repeat` 无限自增、每 10 秒写库。（`HIGH` ↔ `LOW` 同理：风速/温度/氧气先高后低，复活旧 `HIGH` 条后下一轮立刻因 `v < highLine` 关掉。）
    - 吞真报警：10:00:00 平台开 `d` → 10:00:20 矿上报 `e`，`d` 变 `MERGED` → 10:01:00 读数恢复且 `e` 结束，`d` 按 `VALUE_RECOVERED` 关闭（`d.ycbj` 仍是 `MERGED`）→ 10:02:40（距 `e` 结束 100 秒 > 90 秒 `ycbjEndSlack`，距 `d.end` 不到 3 分钟）读数再超 1.8% 且**矿上这次没报** → L387 直接 `resume(d, s)` 保持 `d.ycbj = MERGED` → 本轮 `withDerived()` 隐藏 `d`、`mineLive()` 隐藏 `e`，**页面出现 10 秒空白**；若这次超限只持续 1 个采样点（10:03:00 回落正常，或补算回放下一帧回落），L350 不会触发、L361 直接再关回 `VALUE_RECOVERED + MERGED`，**这条未报真超限彻底丢失**！
  - **怎么改**：L387 改为 `if (d != null && d.dir == dir && d.unmatched() && "VALUE_RECOVERED".equals(d.closeReason) && !t.isAfter(d.end.plus(p.mergeGap())))`。
  - **该补什么测试**：`RealtimeDetectorTest` 补“状态位结束 3 分钟内真超限另开 `HIGH` 不震荡”、“上限恢复 3 分钟内低于下限另开 `LOW`”；`HandoverTest` 补“对上后读数恢复、矿上结束 100 秒后再超限 1 个点且矿上未报，新开 `PENDING` 条不丢”。

- **高 · AlarmEvent.java:72-74 & RealtimeDetector.java:150-152、L350-355、L435-439、L498-510 · 问题：矿时钟比库时钟快 >90 秒时（哈密能源已实测 +79 秒，仅差 11 秒），`until(now)` 返回 `now < start` 造成区间倒挂，进行中的矿上报报警被当成“未覆盖/已结束”，凭空多开平台条；快 >120 秒时连 `match()` 也对不上，快 >3.5 分钟会标成假 `UNREPORTED`。**
  - **什么次序的数据会触发**：库时钟 `now = 10:00:00`，矿时钟快 95 秒，读数 `t = 10:01:35`（超限），矿上同时正常报了未结束 `e`（`start = 10:01:35, ended = false`）。`e.until(now)` 返回 `10:00:00`；L437 `coveredByYcbj` 比较 `e.until(now) (10:00:00) >= t - 90s (10:00:05)` 为 **`false`** → 平台多开一条（若原本已 `MERGED`，L350 还会把仍在报着的矿上报警误关为 `YCBJ_ENDED` 再开新条）。若矿时钟快 130 秒（仍在 `AlarmTally.MAX_AHEAD = 5m` 内），L500 `from = 10:00:10 > e.until(now) = 10:00:00` 且 `to = 10:02:00 < e.start = 10:02:10`，`match()` 也完全失配。
  - **怎么改**：① `AlarmEvent.until(now)` 未结束时返回 `now.isAfter(start) ? now : start`；`Derived.until(now)` 活跃时返回 `now.isAfter(lastSeen) ? now : lastSeen`；② `coveredByYcbj` 对 `!e.ended()` 只要 `!e.start().isAfter(t.plus(p.matchSlack()))` 即返回 `true`；③ L350 增加校验，仅当 `matchedKey` 对应矿上记录已结束（或已不在 `ycbj` 中）才走 `YCBJ_ENDED`。
  - **该补什么测试**：`RealtimeDetectorTest` 补“矿时钟快于库时钟 100 秒 / 180 秒，矿上正报着未结束报警时不另开；已对上时不误关 `YCBJ_ENDED`；平台先判后矿上报能正常 `MERGED`”。

- **高 · RealtimeDetector.java:240、L331-338、L384、L391-396、L449 · 问题：`event_uid`（`RT|测点|方向|start`）在矿离线恢复、测点闪失恢复、`RULE_CHANGED` 恢复、时间回拨四种路径下都会碰撞，导致 SQLite `ON CONFLICT(event_uid) DO UPDATE` 把已关闭行覆写回 `ACTIVE / PENDING`，甚至 `open` 和 `settling` 同持两个相同 `uid` 的对象在同批事务里互踩。**
  - **什么次序的数据会触发**：
    1. 10:00:00 读数 `t = 10:00:00, v = 1.5` 开出 `RT|S|HIGH|10:00:00` → 10:11:00 矿离线，按 `MINE_OFFLINE` 关掉（`end = 10:00:00, UNREPORTED`），下一轮被 `collect` 移出 `open` → 10:12:00 同矿别的测点先上传使矿恢复在线，测点 S 尚未发新读数，`SENSOR_INFO` 仍是 `t = 10:00:00, v = 1.5`（距 10:12 仅 12 分钟 < 30 分钟不算 `stale`）→ L392 建出**同 `uid`** 新条，直接覆写 SQLite 里已关的 `MINE_OFFLINE` 行（重置 `state=ACTIVE`、`ycbj_match_state=PENDING`）。
    2. 测点消失 2 轮按 `SENSOR_REMOVED` 收尾、第 3 轮以相同 `valueTime` 回来（或 `alarmMax` 短暂变空再恢复），若旧条还在 `settling`（如仍 `PENDING`），`open` 与 `settling` 同时持有两个相同 `uid` 对象！
    3. `Dir.STATUS`：`MINE_OFFLINE`（L336）和 `SENSOR_REMOVED`（L240）都没清 `statusRun`，矿/测点恢复后即使来了新读数 `10:12:00`，L384 仍取旧 `statusRun = 10:00:00`，再次撞上旧 `event_uid`。
  - **怎么改**：① `SENSOR_REMOVED`、`MINE_OFFLINE` 及 `cycle` 末尾不在 `present` 里的测点都执行 `statusRun.remove(code)`；② 维护 `Map<String, LocalDateTime> closedAt` 记录每个测点最后一次非 `VALUE_RECOVERED` 收尾时已处理过的 `lastSeen`（重启从 `loadOpen` 恢复），若新读数 `!t.isAfter(closedAt)`（含回拨的旧帧）不再以旧帧重开；对时间回拨也加 `!t.isAfter(d.lastSeen)` 保护。
  - **该补什么测试**：`RealtimeDetectorTest` 补“矿离线后 12 分钟恢复、该测点仍是离线前那帧读数不撞 `uid` 不重开”、“`SENSOR_REMOVED` 后同读数回来不出现双 `uid`”、“`Dir.STATUS` 矿离线恢复后 `statusRun` 从新读数重新算”。

- **高 · RealtimeDetector.java:504（联动 DbCollector.java:650）· 问题：“矿上结束后读数还超才另开”的新条，如果矿上之前那条是短报警（持续 <30 秒），后端重启后 `match()` 或 30 分钟对账 `lateMerge()` 会把它误合并到之前已结束的矿上报记录上，导致真报警从页面和今日统计中消失。**
  - **什么次序的数据会触发**：矿上报一条 10 秒短报警 `e`（`10:00:50 ~ 10:01:00`）；读数一直超限，100 秒后 `10:02:40`（> 90 秒 `ycbjEndSlack`）平台另开 `n`（`start = 10:02:40`）。
    - 若 `10:03:00` 重启，`n` 接回来 `restored = true`（`knownEnded` 丢失）。`match()` 中 `from = 10:02:40 - 2m = 10:00:40`。因为 `e.start (10:00:50)` 不早于 `from`，L504 `e.start().isBefore(from)` 为 `false`，而 `e.end (10:01:00) >= from`，`n` 被误标 `MERGED` 到 `e`、立刻从大屏消失！（`SeamTest:252` 把 `e` 设成 11 分钟长报警 `09:50 ~ 10:00:10`，避开了这个 30 秒盲区。）
    - 即使不重启，30 分钟对账跑 `DbCollector.lateMerge()`（L650）时，只看 `e.start` 落在 `n.start - 2m, n.end + 2m` = `10:00:40, 10:06:00`，也会把 `n` 误改成 `LATE_MERGED` 到旧 `e`！反过来，若矿上漏传的是一条 `09:50 ~ 10:05` 的长报警、次日补传，`e.start < 10:00:40` 时 `lateMerge` 又漏合。
  - **怎么改**：L504 改为 `if (d.restored && e.ended() && e.until(now).isBefore(d.start.minus(p.ycbjEndSlack()))) continue;`；`DbCollector.lateMerge()` L650 改为区间重叠判断，并对非 `STAT_EXTREME` 记录同样跳过 `e.ended() && e.until(now).isBefore(d.start.minus(detectProps.ycbjEndSlack()))`。
  - **该补什么测试**：`SeamTest` 补“矿上 10 秒短报警结束后 100 秒读数还超另开，重启后及 30 分钟对账后均不被旧短报警误合并”以及“跨 10 分钟的长矿上报次日补传能正常 `LATE_MERGED`”。

- **中 · RealtimeDetector.java:234、L314-318 · 问题：测点正在平台报警中，若在库里被修改 `SENSOR_VALUE_TYPE`（变空或非 `MN`）、`SENSOR_TYPE`（改 `4002`/`1001`）、`1004` 改名含“局扇”或 `UPDATETIME_VALUE` 变空，该条报警会永久卡在进行中。**
  - **什么次序的数据会触发**：`d` 在 `open` 里 `active = true` → 实时表该测点改属性（但仍 `IS_VALID='Y' AND IS_NEW='Y'`）→ L234 把它加入 `present`（不走 `SENSOR_REMOVED`），随后 `judge()` 在 L314–317 直接 `return`，跳过了 L318 之后的全部关单逻辑 → `d` 永久 `ACTIVE`、每 60 秒写库、重启后继续接回。
  - **怎么改**：将 `Derived d = open.get(s.code());` 提到 L314 之前；命中 L315/L317 且 `d != null && d.active` 时以 `RULE_CHANGED` 收尾并清 `statusRun`；`valueTime == null` 时对非气体以 `COLLECT_GAP` 收尾。
  - **该补什么测试**：`RealtimeDetectorTest` 补“进行中测点 `valueType` 变空 / `1004` 改名带局扇 / `type` 改 `4002` 时按 `RULE_CHANGED` 收尾”。

- **中 · RealtimeDetector.java:325 · 问题：`notReal` 盲信 `s.warn()` 中的 `004/005/006`，一旦 `WARN_STATUS` 卡死在 `004`（3.9c/3.9d 专门治理的老孤儿），该测点即使读数正常更新、状态位为 0，也会被永久屏蔽，真超限完全判不出。**
  - **什么次序的数据会触发**：测点历史断线已恢复（`SENSOR_STATUS10 = 0`，或断线满 24 小时已被 3.9c 退出进行中、`closeOrphans` 已不再视作 `ycbjFault`），但 `SENSOR_INFO.WARN_STATUS` 仍卡在 `"004"` → 测点真超限且矿上未报 → L325 因 `FAULT_TYPES.contains(s.warn())` 判 `notReal = true` 直接返回，漏报！
  - **怎么改**：`SENSOR_INFO` 与报警增量在同一个只读事务中读取，`notReal` 改为只看 `(st & Codes.ST_NOT_REAL) != 0 || ycbjFault || stale`（不再单凭可能卡死的 `s.warn()` 屏蔽）。
  - **该补什么测试**：`LiveAlarmTest` 补“卡死在 `WARN_STATUS=004` 且 004 已结束或满 24h 退出后，真实超限仍能判出”（并同步调整 `RealtimeDetectorTest:167` 为通过 `ycbj` 未结束 `004` 或状态位 128 触发）。

- **低 · RealtimeDetector.java:404-407 · 问题：`lowLine(s)` 未校验 `disAlarmMin < alarmMax`，若矿上把 `DIS_ALARM_MIN` 误填成大于上限的脏值，低于下限报警会永远不恢复。**
  - **怎么改**：加上 `(!positive(s.alarmMax()) || dis < s.alarmMax())`；**需要查库确认**三个库 `LOW_TYPES` 测点的 `DIS_ALARM_MIN` 有无异常大值（>= `ALARM_MAX` 或 > 正常量程）。
  - **该补什么测试**：`RealtimeDetectorTest` 补一条 `disAlarmMin >= alarmMax` 时退回 `alarmMin` 解除的用例。

---

### 2. 统计判定器（`StatDetector`）

**结论：查出 2 个高危、3 个中危、1 个低危问题；最致命的是新未报统计超限会被 3 分钟内已 `MERGED` 的隐藏记录吞掉，以及报警增量失败时 `detectStats` 仍拿过期报警跑判定（会把正常报警与哈密标校误判成未报）。**

- **高 · StatDetector.java:188-216 & DbCollector.java:453-456 & DerivedAlarmStore.java:70-73 · 问题：`StatDetector` 查附近已有平台记录时没有过滤已 `MERGED`/`LATE_MERGED` 的记录，导致 2～3 分钟内新发生的未报统计尖峰被吸收进隐藏记录、彻底丢失。**
  - **什么次序的数据会触发**：10:00:00 平台实时判出 CH4 1.2% → 10:00:10 矿上报 `001`（`10:00:10~10:00:30`），平台条对上（`ycbj = MERGED`）并于 10:00:40 结束 → **10:03:00**（距矿上结束 2.5 分钟，超出 `matchSlack = 2m`、矿上未报）CH4 出现 2.5% 尖峰，1 分钟实时采样未踩中 → 10:10 `StatDetector` 跑：L178 `ycbjAround(10:01, 10:05)` 不与矿上 `10:00:10, 10:00:30` 重叠（放行）；L189 `nearby(10:00, 10:06)`（`mergeGap = 3m`）查出已 `MERGED` 的旧平台条 `10:00:00, 10:00:40` → L204–215 把 2.5% 写进这条**对外完全隐藏的 `MERGED` 行**后直接 `return`！结果 2.5% 真超限既不计数也不展示也不播报，彻底丢失。（`recent` 中已 `MERGED`/`LATE_MERGED` 的统计条同理。）
  - **怎么改**：`StatDetector` L188 只收集 `d.unmatched()`；`DbCollector.nearby`（L454）只收集 `d.unmatched()`；`DerivedAlarmStore.overlapping`（L71）SQL 加 `AND ycbj_match_state NOT IN ('MERGED', 'LATE_MERGED')`。
  - **该补什么测试**：`StatDetectorTest` 与 `SeamTest` 补“前一条平台条已 `MERGED` 结束，2.5 分钟后统计检出矿上未报的新尖峰，必须新开 `STAT` 条而不被旧 `MERGED` 条吞掉”。

- **高 · DbCollector.java:226-235、L715-720 · 问题：报警增量失败（或实时停摆）期间 `alarms.loaded()` 仍为 `true`，但 `detect()` 和 `statsCycle()` 照旧拿过期的 `alarms` 跑判定，把矿上正常上报的报警和哈密标校（007）误判为 `UNREPORTED` 平台报警并写进 `decided`（不再重判）。**
  - **什么次序的数据会触发**：Oracle 报警增量超时 5 分钟（`r.alarmError() != null`，或增量落后等待全量重试 `wantAlarms == false`），期间矿上正常报了 001 超限和 007 标校。① `realtimeCycle` 在 L235 仍调用 `detect(r.now())`，看不见新 001 → 误判平台报警、90 秒后记 `UNREPORTED`、且推进 `covered`；② `statsCycle` 在 L720 仍调用 `detectStats()`，看不见新 001/004/007 → 哈密晚到的标校直接被判成未报气体超限、触发前端统计补检语音播报，且写入 `decided` 后永不重判。
  - **怎么改**：① `realtimeCycle` 仅在 `r.alarmChanges() != null` 时调 `detect(r.now())`（否则不推进 `covered`，恢复后若缺口 ≥ 2 分钟由补算兜底）；② `statsCycle` 在 `pAlarm.failsInRow() > 0` 或 `pAlarm.okAt()` 滞后超过 2 分钟时跳过 `detectStats`（等下次 5 分钟，60 分钟回看仍在）。
  - **该补什么测试**：`SeamTest` 补“报警增量连续失败期间，实时和统计均不拿过期报警跑判定；恢复后正常对齐不产生假 `UNREPORTED`”。

- **中 · StatDetector.java:188-216 · 问题：`near` 未按方向 `dir` 过滤，同测点 3 分钟内先出现低于下限（`LOW`）后出现超上限（`HIGH`）时，后者直接被静默丢弃；且 `recent` 命中时跳过了 `lookup.nearby()`。**
  - **什么次序的数据会触发**：风速/氧气/温度测点 10:01:00 低于下限（`LOW`）记入 `recent`，10:02:30 超上限（`HIGH`）→ L188 把 `LOW` 条放入 `near`，L189 因 `near` 非空不查 `nearby()`，L197 `if (d.dir != dir) continue` 跳过，L215 直接 `return` → `HIGH` 报警消失。
  - **怎么改**：L188 过滤 `d.dir == dir`（或先只按 `d.dir == dir` 查 `recent` 和 `nearby`，仅对同向/实时 `STATUS` 归并；`HIGH` 与 `LOW` 互不吞并）。
  - **该补什么测试**：`StatDetectorTest` 补“同测点 2 分钟内先低限后高限，两条都判出”。

- **中 · StatDetector.java:109-110、L124-133、L213 & DerivedAlarmStore.java:35 · 问题：`StatDetector.unsaved` 暂存的“老实时记录”若在重试前已被 `reconcile().lateMerge()` 改成 `LATE_MERGED`，下一轮 `statsCycle` 刷写 `unsaved` 会把 SQLite 里的 `ycbj_match_state` 覆写回 `UNREPORTED`（复活已合并记录）。**
  - **什么次序的数据会触发**：老实时条 `rt`（`UNREPORTED`）出内存后，`statsCycle` 给它补峰值但 SQLite 写失败，`rt` 留在 `unsaved`（它不在 `recent` 里，所以 L124 不会重对矿上报警）→ 30 分钟对账 `lateMerge()` 成功把 SQLite 该行更新为 `LATE_MERGED` → 下轮 `statsCycle` 刷写 `unsaved` 时全字段 `UPSERT`，把 `ycbj_match_state` 盖回 `UNREPORTED`、`matched_ycbj_key` 盖回 `NULL`。
  - **怎么改**：给老记录补峰值时走专用 `updatePeak(uid, peak, peakTime, nowMs)`，或在 `DerivedAlarmStore.UPSERT` 中保护 `ycbj_match_state` 不可从 `MERGED`/`LATE_MERGED` 回退。
  - **该补什么测试**：`SeamTest` 补“老记录补峰值写失败留在 `unsaved` → 对账 `lateMerge` 置 `LATE_MERGED` → 下一轮 `statsCycle` 补写后 `LATE_MERGED` 不回退”。

- **中 · DbCollector.java:438 · 问题：`detectStats()` 漏判 `!restored`（对比 `reconcile()` L608 已判 `restored`）。**
  - **什么次序的数据会触发**：启动时首次 `detect()` 因 SQLite 被锁失败（`restored == false`），随后锁释放而 `statsCycle()` 先跑到 `detectStats()` → `statDetector.restore()` 尚未运行就判出新条，紧接着下轮 `detect()` 跑 `restore()` 调用 `recent.clear()` 把刚判的清出内存。
  - **怎么改**：L438 改为 `if (statDetector == null || !restored || !alarms.loaded() || sensors == null) return;`。
  - **该补什么测试**：`SeamTest` 补“首次 `detect` 读本机库失败后，`statsCycle` 不先跑 `detectStats`”。

- **低 · 统计与实时同一次算两条的残留时序缝（RealtimeDetector.java:377-396）& 乱序极值 `repeat` 少记（StatDetector.java:112,199）**：正常实时早于统计 5～10 分钟，`StatDetector` 查 `nearby` 不会重复；但若 10:04:50 尖峰先被统计判出 `STAT`（如张双楼统计时钟快 1 分钟）、10:06:30（3 分钟内）实时又超限，`RealtimeDetector` 不查 `StatDetector` 会另建 `RT`（默认 3 分钟合并下 `alarmToday` 仍是 1，但 `alarmTodayRaw`/`alarmTodayPlatform` 为 2，若领导关合并或开气体不合并则 `alarmToday` 变 2）。另 `StatDetector` 按 `Stat::start` 排而非按 `ext` 排，晚到的较早 `ext` 落入已有 `recent` 窗口时 L199 `ext.isAfter(d.end)` 为假、`repeat` 不加 1；**需要查库确认** `ScreenLiveTest` 里 <1% 缺 `MAXTIME`/`MINTIME` 的统计行里有无超限行（目前缺时刻直接跳过）。

---

### 3. 停机补算和重启（`MonitorBackfill`、`DbCollector`）

**结论：查出 2 个高危（部署当天必踩的“历史回放报警冲上当前报警响语音”+ 多测点 `sweep` 误杀活跃报警/断点重开重复条）与 3 个中危问题；前两项为 P0 必改。**

- **高 · DbCollector.java:269、L324-339、L667-681 · 问题：补算期间（包括首次上线从 0 点补算的几分钟），每片 5 分钟日表回放完让出线程时，`realtimeCycle()` 会照常 `rebuild()`；凡正好跨过 5 分钟切片边界的历史报警（哪怕是矿上 7 秒后就正常报了的！），都会以 `active = true` 被推上大屏 `ongoing`，在领导电脑上炸全屏红晕并拉响 2 遍语音警报！**
  - **什么次序的数据会触发**：下午 15:00 首次部署（水位空，从 00:00 补到 15:00）。凌晨 03:04:55 某矿 CO 达 30ppm，03:05:02 矿上正常报了 001。补算跑完切片 `[03:00, 03:05)` 时，`MonitorBackfill.asOf(03:05)` 看不见 03:05:02 的矿上报警，`detector.open` 留下 `RT|CO|HIGH|03:04:55`（`active = true, PENDING`），写库进 `recentDerived` 后让出线程 → 排队的 `realtimeCycle()` 跳过 `detect()` 后调 `rebuild()` → `withDerived()` 把这条 12 小时前的历史回放态当未结束事件给出 → `SnapshotBuilder` 放入 `ongoing` → 前端 `useAlarmMoment` + `useAlarmSound` 立即全屏红晕 + 语音播报“注意，XX矿，一氧化碳超限……”！半秒后切片 `[03:05, 03:10)` 跑完它立刻对上消失。
  - **怎么改**：在 `DbCollector.withDerived()` 中，当 `gap != null` 时不纳入 `detector.current()` 里正在回放的 `active` 记录（`recentDerived` 中 `d.active && d.backfilled` 也暂不作为未结束事件放出），等 `gapDone()` 完成后通过 `rebuild()` 统一放出真正持续到此刻的报警。
  - **该补什么测试**：`MonitorBackfillTest` 补“补算途中跨 5 分钟切片边界的历史超限，期间插入 `realtimeCycle()` 产出的快照 `ongoing` 为空，补算完成后若此刻仍超限才出现在 `ongoing`”。

- **高 · RealtimeDetector.java:266-272、L321 & MonitorBackfill.java:103,127 · 问题：回放跳过逻辑 `now.isBefore(d.active ? d.lastSeen : d.end)` 有两处漏洞：① 比较的是回放时刻 `now` 而非该测点读数时刻 `s.valueTime()`，多测点环境下其他测点触发 10 秒 `sweep` 会拿该测点报警前的旧正常读数把重启前活跃报警错关掉；② 用严格 `<` 而非 `<=`，对 `SENSOR_FAULT`/`MINE_OFFLINE`/`COLLECT_GAP`/`SENSOR_REMOVED`（`d.end == d.lastSeen`，本身是超限帧）在断点重试或重启补算时不会跳过 `t == d.end`，凭空多判一条重复报警或撞 `uid`。**
  - **什么次序的数据会触发**：
    - 场景 A：10:00:30 记水位 → 10:00:45 甲烷 A 正常 0.3 → 10:01:05 A 超限 1.5 开 `d`（`lastSeen = 10:01:05`）→ 10:01:10 重启 → 10:30 补算：10:00:45 记 `latestA = 0.3@10:00:45`。若日表里 A 的超限帧是 `10:01:06`（或未入日表），而同矿测点 B 在 `10:01:05`（或 `10:01:15`）触发 `sweep` → `judge(now=10:01:05, s=A@10:00:45/0.3)` → L321 `10:01:05.isBefore(10:01:05)` 为 **`false`** → L361 拿 10:00:45 的 `0.3` 直接 `VALUE_RECOVERED` 关掉 `d`！下帧 1.5 再 `resume` 变成 `repeat = 2`（超 3 分钟更是拆成两条）。
    - 场景 B：温度测点 09:20 读 35°C、09:21 读 35°C、09:22 断线（`close(d, 09:21, "SENSOR_FAULT")`），该片写库失败或重启从 09:20 补算 → 回放到 `09:21` 时 `09:21.isBefore(09:21)` 为 `false` → `d.closeReason != VALUE_RECOVERED` → 凭空多开一条 `09:21~09:21`！
  - **怎么改**：L321 改用 `s.valueTime()` 且判断 `<= max(d.lastSeen, d.end)`：当 `replaying && d != null && !s.valueTime().isAfter(bound)` 时，若 `!d.active` 直接 `return`；若 `d.active` 仅执行 `mineOffline` 和基于 `d.lastSeen` 的 `stale`（`COLLECT_GAP`）检查，绝不拿旧读数 `s` 的值/状态关单。
  - **该补什么测试**：`SeamTest` 补“双测点环境，重启前刚开报警、日表该点下帧晚到 10 秒时，另一测点 `sweep` 不误关”及“`SENSOR_FAULT`/`MINE_OFFLINE` 刚收尾就重启（或写库失败重试），补算不重复开条”。

- **中 · DbCollector.java:352-385 · 问题：`gapStats()` 期间 `gap != null` 仍暂停实时判定。补算长停机（如 12～48 小时）时，`gapStats()` 跑完 12～48 段统计需 30 秒～3 分钟，期间 `g.to, now` 若在 30 秒～2 分钟内会被直接跳过（`< gapMin` 不二次补算、实时又停着），漏掉该段开关量报警；超 2 分钟则会再触发一轮多余补算。**
  - **什么次序的数据会触发**：停机 24 小时，日表在 10:10:00 追平（`g.to = 10:10:00`），随后 `gapStats()` 查 25 小时统计耗时 70 秒到 10:11:10 结束并置 `covered = 10:10:00` → 10:11:15 实时判定 `now - covered = 75s < 2m` 不补算，直接推进 `covered = 10:11:15` → `[10:10:00, 10:11:15)` 漏实时判定。
  - **怎么改**：把 `gapStats` 从 `gap` 拆成独立字段（如 `gapStatsAt` / `gapStatsEnd`），日表追平即 `gap = null` 立刻恢复实时判定，统计补判在后台继续分片跑。
  - **该补什么测试**：`MonitorBackfillTest` 补“日表追平后 `gapStats` 耗时 90 秒期间，实时判定照常运行不漏段”。

- **中 · DbCollector.java:300,335,352,387-399 · 问题：超过 1 小时的停机补算在中途出错重试时，新的 `startGap` 以断点 `covered` 作为 `g.from`，导致前半段的 5 分钟统计永不补判。**
  - **什么次序的数据会触发**：停机 6 小时（04:00～10:00），日表补到 07:30（`covered = 07:30`）时 Oracle 超时 → 1 分钟后从 07:30 重试，`g.from = 07:30` → 日表补完后 L352 从 `07:30 - 60m = 06:30` 补统计 → **`04:00 ~ 06:30`（2.5 小时）的 5 分钟统计漏判**！（`MonitorBackfillTest:253` 只停了 1 小时，09:30 − 60m 刚好盖回 09:00，没测出来。）
  - **怎么改**：在 `DbCollector` 单独保留 `gapStatsFrom`（首次 `startGap` 记 `from.minus(p.statsLookback())`，中途失败重试不覆盖，只在统计补完或放弃时清空）。
  - **该补什么测试**：`MonitorBackfillTest` 补“停机 4 小时、补到第 2 小时超时重试，第 1 小时的 5 分钟统计尖峰仍能补出”。

- **中 · MonitorBackfill.java:119,129-133 & OracleSource.java:200-217 & OracleDbs.java:62-65 · 问题：补算尾部遇郭家河（晚传 10～18 分钟）/ 哈密（晚 ~3 分钟）会漏尾段并误关 `MINE_OFFLINE`；跨年 01-01 00:00～00:01 表名单未刷新会短暂报 `MISSING_TABLE`；跨日零点分表归属存在未核实风险。**
  - **什么次序的数据会触发**：① 重启补算到 `now` 时，郭家河最近 15 分钟尚未上传，日表无行 → `MonitorBackfill` 既漏判又因 `mineSeen` 落后 >10 分钟把郭家河进行中报警按 `MINE_OFFLINE` 截断；② 12-31 白天解析程序建明年日表，但 `OracleDbs` 只在 `00:01/05/15` 刷表名单，01-01 00:00～00:01 补算/查日表会抛 `MISSING_TABLE`（1 分钟后自愈）；③ 跨自然日 23:59～00:01，**需要查库确认**时钟快于库的矿（哈密 +79 秒）写进哪一天日表：若解析程序按入库日写进昨天表而 `UPDATETIME` 写今天 `00:00:xx`，`TableCatalog.split()` 按 `UPDATETIME` 拆天会漏掉这 1 分钟。
  - **怎么改**：12-31 下午（如 16:00/23:50）加一次 `dailyRefresh`；补算遇单矿晚传结合第 5 问的单矿恢复延迟补算一并兜住。

---

### 4. 写本机库（`DerivedAlarmStore`、`DbCollector`、`LocalDb`）

**结论：查出 1 个高危（毒丸行整批回滚永久锁死该库落盘与水位）和 3 个中危问题（事务回滚残留假 `d.id`、`lateMerge` 写前改内存、`VACUUM INTO` / 锁争用与磁盘满放弃补算）。**

- **高 · DerivedAlarmStore.java:49-61（联动 DbCollector.java:283-293,324-332,464-472）· 问题：一批一个事务中只要有 1 条记录违反 SQLite `CHECK` / `NOT NULL` 约束，整批全部回滚，且该条永远保持 `dirty = true`，此后每一轮都会连累同一批所有合法报警一起失败，导致该库永远写不进一条新报警、水位永远停住。**
  - **什么次序的数据会触发**：任意 1 条 `Derived` 触发 LocalSchema.java:150-190 的约束（例如配置里出现非 12 位矿编码、异常时间串格式化非 19 位、或后续改动引入非法 `state`/`end_time` 组合）→ `save(ds)` 抛 `DataIntegrityViolationException` 整批回滚 → `Derived.saved()` 不执行 → 毒丸行留在 `open`/`settling`/`unsaved` 且 `dirty = true` → 每 10 秒/5 分钟反复回滚、所有合法报警永久写不进去、水位不再推进。
  - **怎么改**：`save()` 捕获 `DataIntegrityViolationException` 时降级逐条事务保存：合法的照常提交，违规的那一条打 `ERROR` 日志（打印完整 `Derived` 字段）并标记不再重试（清 `dirty`），避免永久毒化整批；瞬时故障（`SQLITE_BUSY`、`SQLITE_FULL`、I/O 错误）照旧整批抛出、下轮重试。
  - **该补什么测试**：`DerivedAlarmStoreTest` 补“一批里混入 1 条违反约束的记录时，同批合法记录仍正常落盘、违规条记错且不再连累下一轮”。

- **中 · DerivedAlarmStore.java:51-60 · 问题：事务提交前就原地写了 `d.id`，事务回滚后内存残留假 `id`，污染 `StatDetector` 归属判断、`id` 准确性与落盘日志。**
  - **什么次序的数据会触发**：新批次 `d1, d2` 进 `save()` → `d1` 插入成功、`d1.id` 写成 `42L` → `d2` 因 `SQLITE_FULL` 或锁超时失败 → 事务回滚，SQLite 里无行 `42` → 内存中 `d1.id == 42L`、`d1.writtenAt == null`：① `StatDetector` L213 误把未落盘的 `d1` 认成“本机库老记录”（`writtenAt == null && id != null`）收入 `unsaved`；② 别的库线程插行后再重试 `d1`，库里分配新 id `43` 但 `if (d.id == null)` 跳过，内存 `d1.id` 永久错位；③ `detectStats` L465 漏打 `"统计判出"` 日志。
  - **怎么改**：事务内把查到的新 `id` 放进局部 `Map<Derived, Long>`，等 `db.tx().executeWithoutResult(...)` 成功返回后再回写 `d.id`。
  - **该补什么测试**：`DerivedAlarmStoreTest` 补“批次第二条失败回滚后，第一条的 `d.id` 保持 `null`”。

- **中 · DbCollector.java:646-660 · 问题：`lateMerge()` 在 `store.save(changed)` 成功前就原地把 `recentDerived` 里的对象改成了 `LATE_MERGED`；若写库失败，内存提前隐藏了报警而 SQLite 仍是 `UNREPORTED`，两边不一致长达 30 分钟（直到下次对账 `loadDerived`）。**
  - **怎么改**：写库成功后再改内存对象状态，或在异常分支重新 `loadDerived`。
  - **该补什么测试**：`SeamTest` 补“`lateMerge` 写库失败后，内存快照与本机库状态仍保持一致，下次对账正常落盘”。

- **中 · LocalDb.java:43-50 & DailyJobs.java:142 · 问题：三采集线程 + Web 登录/10 秒 `AccountStatusCache` + 凌晨 03:10 `VACUUM INTO` 共用唯一 SQLite 连接的三种异常后果。**
  - **分别会怎样**：
    1. **磁盘满（`SQLITE_FULL`）**：`detect` / `detectStats` 捕获异常、`dirty` 保留、水位不推进、大屏照常从内存显示，空间恢复后自动补写（设计得好）；**但 `gapSlice` 遇磁盘满连败 3 次（3 分钟）会直接放弃整个停机补算**！且 `AuditLog`/登录/记住我续签失败。
    2. **库文件被锁（外进程 CLI 或杀毒软件持写锁 >5 秒，或 03:10 `VACUUM INTO` 耗时 >10 秒）**：外进程锁超 `busy_timeout=5000ms` 抛 `SQLITE_BUSY`，采集侧捕获重试；**但 `VACUUM INTO` 独占唯一 Hikari 连接**，库长大或磁盘抖动超过 `connectionTimeout=10s` 时，`SessionGuardFilter` 查 `sys_user` 等连接超时，**`/api/screen` 直接报 500**。
    3. **一条违反约束**：见上方高危项（整批回滚永久毒死）。
  - **怎么改**：`DailyJobs.backup()` 记录耗时；`AccountStatusCache.get()` 若查库超时可短时降级用旧缓存（如 60 秒内）避免 03:10 备份偶发 500；磁盘满可给监控告警（日志已记 WARN）。

---

### 5. 矿上断传一段时间、恢复后整批补传

**结论：单矿断传恢复时，`DbCollector.covered` 从未停过，因此 `MonitorBackfill` 根本不会触发；断传 20 分钟漏开关量、断传 50 分钟容易漏开头几段模拟量（且存在统计先到/日表后到的误判风险）、断传 3 小时直接漏掉前 2 小时全部模拟量和全部 3 小时开关量（连巡视卡 24 小时曲线也空 2 小时）。**

三档断传时各层可见性对照（假设中间发生超限且矿上未传 YCBJ；若矿上传了 YCBJ，报警增量/全量对账均能补到）：

| 断传时长 | 实时判定（10s `SENSOR_INFO`） | 5 分钟统计判定（回看 60m） | 停机补算（`MonitorBackfill`） | 实际结果 |
|---|---|---|---|---|
| **20 分钟**（如郭家河日常 10～18 分） | **漏**（只看到恢复时最新一帧；且 >10 分钟已触发 `MINE_OFFLINE`） | **模拟量看得到**（60m 回看全覆盖）；**开关量漏**（统计表无开关量） | 不触发 | 模拟量尖峰兜得住（时长标 `<1分`），**开关量全漏**；注意若统计比日表先入库，可能因日表尚空误判标校/故障 |
| **50 分钟**（如 12-12 玉华 10:46～11:3x） | **漏**（同上） | **临界易漏开头 5～20 分钟**（50m 断传 + 整批补传入库耗时 5～10m + 最多等 5m 下一轮 `statsCycle`，总延迟 55～65m，60m 窗口直接切掉开头几段）；**开关量漏** | 不触发 | **开头几段模拟量极易漏掉**，**开关量全漏**；且半途遇 `statsCycle` 易发生“统计到了、日表/YCBJ 还没到”的误判 |
| **3 小时** | **漏**（同上） | **前 2 小时全漏**（仅看到最后 1 小时），且**巡视卡 24h 曲线同步空掉前 2 小时**；**开关量漏** | 不触发 | **前 2 小时模拟量 + 全 3 小时开关量全漏，曲线缺 2 小时** |

> **需要查库确认**：12-12 玉华 `10:46～11:3x` 恢复补传时，解析程序把 CDSS（日表）、TJSJ（统计）、YCBJ（报警）三类文件全部写完入库耗时几分钟，以及三类文件入库的先后顺序（统计会不会早于日表和 YCBJ 入库）。

- **最省事又不重复算的补法（直接复用现有组件）**：
  1. 在 DbCollector.java:559-578 `track()` 里监听单矿“从离线（`now - oldLastSeen >= mineOfflineMinutes`）变回在线”的跃迁，登记一个延迟任务 `(mineCode, from = oldLastSeen, to = now, readyAt = now + 5分钟)`（**等 5 分钟**让整批补传的 CDSS、TJSJ、YCBJ 全入库，堵住半成品误判）。
  2. 到 `readyAt` 后，按**单矿**分段补两样（**不暂停同库其他矿的实时判定**）：
     - **单矿日表补算**：给 `OracleSource.monitor` 增一个单矿重载（原 `MONITOR_SQL` 本就带 `MINE_CODE in (?)`，不改执行计划），按 5 分钟一段喂给一个**局部独立**的 `RealtimeDetector`（往前 35 分钟预热标校状态，跳过 `from` 前已判的），判完直接 `store.save()`——靠 `event_uid` 幂等，**不重复算**，且同时兜住开关量与精准起止时长；
     - **单矿统计补算**：对 `from - statsLookback, to` 按 1 小时一段查该矿统计，顺带 `stats.merge(gasOnly(rows))` **把巡视卡断传那几小时的曲线也补平**，再喂 `statDetector.cycle()`——它自带 `decided` + `nearby` 查刚落盘的日表结果 + 矿上已入库的 YCBJ，**天然零重复**。
  3. （若想最先用极小改动止血：可先只做上面第 2 步里的单矿统计补算 + 补曲线，几十行代码即可兜住 50 分钟 / 3 小时模拟量与曲线，只是暂不兜开关量。）

---

### 6. 同一测点矿上正报着别的报警（`002` 断电 / `003` 馈电异常）

**结论：当前代码按整档 `Level.ALARM` 屏蔽（不区分 `001/002/003`），所以矿上正报 `002` 或 `003` 时平台均不另判 `001`；建议 `002` 不必另判，但 `003`（馈电异常）必须另判并合成“超限·馈电异常”。**

- **现在会怎样**：RealtimeDetector.java:229、StatDetector.java:104、DbCollector.java:645 均只判 `lv == Level.ALARM`；SnapshotBuilder.java:370 也见矿上有任意 `Level.ALARM` 就压掉平台条。因此矿上正报 `002` 或 `003` 时，即使读数真超报警值、矿上没报 `001`，平台也不会另开超限。
- **应不应该另判（区分对待）**：
  - **`002`（断电）：不必另判**。在煤矿安全监控（AQ 6201）中，模拟量 `002` 本身就是更高级别的超限断电报警，库里记真实 `MAX_VALUE`，页面显浓度、气体类同样触发全屏报警时刻与语音，不另判可避免同一次超限造重复记录。
  - **中 · RealtimeDetector.java:229 & StatDetector.java:104 & DbCollector.java:645 & SnapshotBuilder.java:370 · `003`（馈电异常）：应该另判！**
    - **什么次序的数据会触发**：某甲烷/CO 测点因接线/开关故障挂着一条长时间未结束的 `003` 馈电异常（注意 3.9c 已定 `003` **不会**按读数正常满 24 小时退出！可挂数小时甚至数天）且已被领导点过静音或早就在屏上 → 挂着 `003` 期间真发生 CH4 1.8% 超限而矿上未传 `001` → ① 页面仍只显示旧的“馈电异常”，不新弹横幅不新响警报；② 结束后 `003` 在库里 `MAX_VALUE` 全为 0、`endedRow` 读数为 `null`，**1.8% 峰值永久丢失**；③ `coAlarm24h`、`overSensors`、曲线当前小时补点（`liveOver` 均只认 `001`）全部漏计；④ 若 `003` 是卡死老记录，会永久屏蔽该测点一切平台超限判定。
    - **怎么改**：覆盖/匹配矿上报警的过滤器只认 `001`、`002`（排除 `003`）；`SnapshotBuilder.platformLive`（L370）在矿上仅报 `003`（不含 `001`/`002`）时，以平台判出的 `001` 为主报警、`003` 进 `companions`（显示 `超限·馈电异常`）。今日计数上：紧邻 3 分钟内 `AlarmTally` 本就按 `(测点, Level.ALARM)` 合成 1 次不多算；若 `003` 挂了 2 小时后突发超限，本就是新险情，多计 1 次合理。且 9 月以来 27 次实测中不会引入任何误报。
    - **该补什么测试**：`RealtimeDetectorTest`、`StatDetectorTest`、`LiveAlarmTest` 补“测点正报着 `003` 时读数超限、矿未报 `001`，平台照判 `001` 并与 `003` 合成 `超限·馈电异常`；矿上正报 `002` 时不另判”。

---

### 7. 进行中和交接（`SnapshotBuilder`、`confirmedYcbj`、`DbCollector.withDerived`）

**结论：单测点不会同时出现“两条都在”（`bySensor` 按测点唯一去重）；但存在 2 处高危交接空档/幽灵在屏（见第 1、3 问）和 1 处中危（>52 小时平台长报警恢复即消失）；`prevLive` 与 `normalSince` 在库断、重启、对账后的行为整体正确（严口径）。**

- **高 · “读数超着、页面上两边都没有”的真交接空档（详见第 1 问 RealtimeDetector.java:387）**：平台条对上矿上条 → 读数恢复、矿上结束 → 90 秒～3 分钟内读数再次超限且矿上未报 → L387 误 `resume` 了已 `MERGED` 的旧条，导致当轮 `withDerived()` 隐藏平台条、`mineLive()` 隐藏已结束矿上条，页面至少空白 10 秒（单点超限时永久丢失）。（另外，矿上结束 90 秒 `ycbjEndSlack` 内的空档是应对哈密晚传的设计取舍，`HandoverTest:184` 已覆盖。）
- **高 · 补算途中出现“历史回放条冒充进行中”（详见第 3 问 DbCollector.java:667-681）**：`gap != null` 时 `withDerived()` 直接拿 `detector.current()`，会把几小时前的历史回放态挂进 `ongoing`。
- **中 · DerivedAlarmStore.java:64-67 & DbCollector.java:676 · 问题：持续超过 52 小时（`eventHours`）的平台报警（如甲烷断线一直挂着超过两天）终于恢复时，立即从“最近恢复”消失，与第十二轮 #9 矿上报长报警口径不一致（且 `LocalSchema.java:195` 已专门建了 `ix_da_end` 索引却没用上）。**
  - **什么次序的数据会触发**：平台判出的 CH4 报警持续挂了 55 小时后恢复（`start = now - 55h, end = now - 1m, state = ENDED`）→ `withDerived()` L676 只看 `d.active || !d.start.isBefore(from)`（为 `false`）直接过滤掉；`loadSince()` L65 也只查 `state = 'ACTIVE' OR start_ms >= ?`。
  - **怎么改**：`loadSince()` SQL 改为 `WHERE db_key = ? AND (state = 'ACTIVE' OR start_ms >= ? OR end_ms >= ?)`；`withDerived()` L676 改为 `d.active || !d.start.isBefore(from) || (d.end != null && !d.end.isBefore(from))`。
  - **该补什么测试**：`DerivedAlarmFlowTest` 补“持续 60 小时的平台报警恢复后，仍在快照近期事件和最近恢复列表中”。
- **低 · SnapshotBuilder.java:377 · 问题：`platformLive` 算 `readingLost` 调用 `broken(s)`，未包含“读数超过 30 分钟没更新”（`!online(s, now)`），与 MineFacts.java:58 注释不一致。** 若平台判出的甲烷/CO 报警随后测点停更 >30 分钟且未置故障位，`readingLost` 仍为 `false`。补上 `|| !online(s, now)` 即可。
- **已核查无问题**：
  - **不会“两条都在”**：SnapshotBuilder.java:194-203 的 `bySensor` 按测点去重，`platformLive` 遇矿上报 `Level.ALARM` 返回 `null`、遇故障则合成一条。
  - **`prevLive` / `normalSince`**：库断时快照冻在 `dataNow`，两者保原状；库断超 10 分钟恢复时 `trackNormal`（L495）清空 `normalSince` 从头记（往严里）；重启后 `prevLive = null`（走 2 小时回退窗）、`normalSince` 清空从头记；对账全量 `ALARM_FULL_SQL` 带 `ENDTIME is null`，不丢未结束记录，`prevLive` 与 `normalSince` 衔接正常。

---

### 8. 计数和合成一行（`AlarmTally`、`Incidents`、`ScreenProjector`）

**结论：发现 1 个高危（`003` 的 `MAX_VALUE = 0` 会把同簇下限报警的真实最低值篡改成 `0`）和 1 个中危（同秒 `001 + 004` 在 `001` 续报进行中时 `004` 凭空消失）；跨零点、孤儿、平台与矿上混串的计数与合并逻辑基本对齐，另有 4 种设计口径内的“次数 ≠ 列表行数”情况需知情。**

- **高 · Incidents.java:113,134-139 · 问题：`endedOf()` 遍历整个 `done` 调用 `worse(peak, e)` 时，未排除不带有效读数的 `003` 馈电异常（Oracle 里 `MAX_VALUE` 全为 `0`），会把合成行里下限报警（氧气/风速/温度）的最低读数篡改成 `0`！**
  - **什么次序的数据会触发**：氧气测点（报警下限 18.5%）10:00:00 先报 `003`（`maxValue = 0.0, low = false`），10:01:00 再报低于下限 `001`（`minValue = 17.5, low = true`），都已结束并在 3 分钟内合成一行 → `endedOf` 遍历第 1 条 `003` 把 `peak` 置为 `0.0`，遍历第 2 条 `001` 走 `e.low() ? Math.min(0.0, 17.5)` 得到 **`0.0`** → 页面显示“氧气超限 0% · 报警下限 18.5%”！
  - **怎么改**：`worse()` 仅对同类型或 `VALUE_TYPES` 且 `e.low() == main.low()` 的事件参与最值比较（跳过 `003` 等非读数类型）。
  - **该补什么测试**：`IncidentsTest` 补“先 `003`（`maxValue=0`）后低于下限 `001`（`minValue=17.5`）合成一行，峰值仍为 `17.5` 而非 `0.0`”。

- **中 · Incidents.java:63-71,80-89 · 问题：同一时刻开始的不同档（如 10:00:00 同时报 `001` 和 `004` 且都结束），若 3 分钟内又有同测点 `001` 正在进行中，`004` 被 `absorbed` 吸走后既未并进进行中也没出已结束行，在 `alarms[]` 列表里整条凭空消失；且 `absorbed` 未保留 `end`，若同秒 `004` 比 `001` 晚结束，合成行的 `end` 偏早。**
  - **什么次序的数据会触发**：测点 S 在 10:00:00 同秒开始 `001`（10:00~10:01）和 `004`（10:00~10:01），10:02:00 又开始 `001`（进行中）→ L70 把 `004` 从 `rest` 移进 `absorbed` → L86 把已结束 `001` 并进进行中的 `001` 计数、`done` 变空 → `absorbed` 里的 `004` 无人消费，彻底消失！
  - **怎么改**：`absorbed` 保存原 `AlarmEvent` 列表而非仅 `type` 字符串；当 L86 把 `done` 滤空时，若被并掉的 `same` 在 `absorbed` 里吸走了别档事件，将它们放回 `ended` 单独成行；合并时 `end` 也纳入 `absorbed` 的结束时间。
  - **该补什么测试**：`IncidentsTest` 补“10:00 同秒 `001 + 004` 结束、10:02 `001` 进行中，列表中 `004` 不消失”。

- **关于“今日报警次数 vs 列表行数”及其他场景核对**：
  - **正常口径一致**：在无截断、无孤儿时，`AlarmTally.day` 与 `Incidents` 共用同一套 `AlarmTally.runs()`，跨零点均按 `t.toLocalDate().equals(at.toLocalDate())` 切日不跨天合并。
  - **4 种按设计本就会对不上的场景（非 Bug，对账与答疑需留意）**：① 已结束列表截断前 40 行（`ENDED_MAX = 40`）；② 今日没结束又不算进行中的孤儿：计入今日报警，不出现在 `alarms[]`（已测）；③ 同一次里 `001` 刚结束、`003` 进行中：计数算 1 次，列表出 2 行（已测，避免把超限藏进馈电异常）；④ 同秒 `001 + 004`：`alarmToday` 算 1、`faultToday` 算 1，列表合成 1 行；时钟快超 5 分钟的报警：计数不算、列表照给。
  - **平台与矿上混在一串里**：同测点同档 3 分钟内自动合成 1 次，计数不错；若顺序为“平台未报 → 2 分钟后矿上报”，`main` 取最后一条（`MINE`），合成行会不带“实时值”小标（符合 `首页接口字段.md` L89 约定）。

---

### 9. 前端接着同一条报警（`rootId`、报警时刻、声音、统计补检）

**结论：发现 2 个高危问题（已结束前 40 条硬截断会把晚到的统计补检甲烷/CO 超限直接挤掉导致前端不弹不响；`roots` 满 5000 整表 `clear()` 会打断长挂机时的交接映射导致重弹重响丢静音）和 1 个低危小隐患；另外第 3 问后端补算透出历史 `active` 条会直接引爆前端误弹误响。**

- **高 · ScreenProjector.java:66,390-393 & useStatNotice.js:40 · 问题：`/api/screen` 的 `alarms[]` 把所有矿、所有档的已结束行按结束时间硬截断为 40 条；5 分钟统计天生晚 5～20 分钟（尤其郭家河晚 10～18 分钟），一旦这期间全集团结束的开关量/故障超过 40 条，统计补检出的未报甲烷/CO 超限会被截断掉、根本发不到前端，`useStatNotice` 永远不弹短横幅也不念语音！**
  - **什么次序的数据会触发**：10:05 某矿发生未报甲烷/CO 短超限，10:20 `statsCycle` 检出（`end = 10:05:00`）；10:06～10:20 全集团 11 矿因分站切直流或触点抖动共结束 41 条报警/故障 → `ScreenProjector.alarms()` 按 `end` 倒序 `.limit(40)` 直接截掉 `10:05:00` 的 `STAT` 行 → 前端完全收不到，该响没响、该弹没弹！
  - **怎么改**：`ScreenProjector.alarms()` 在截完前 40 条后，扫描剩余 `ended`，把近 60 分钟内未报的 `STAT` 井下甲烷/CO 超限（`STAT` + `unreported` + `gas != null` + `end >= now - 60m`）保底追加进 `out`（每天仅 0～几条，几乎无开销）。
  - **该补什么测试**：`ScreenProjectorTest` 补“存在 45 条更新结束的普通报警/故障时，15 分钟前的未报 `STAT` 气体超限仍保留在 `alarms[]` 中”。

- **高 · alarmBaseline.js:22-30 · 问题：`roots` 表对列表里每条已结束报警都写入（全集团日均 150～500 条），长挂 10～30 天触达 5000 时整表 `roots.clear()`，注释“清了以后照 `mergedFromId` 还认得出来”在连续交接和超 52 小时报警两种场景下不成立，会瞬间导致正在报的气体报警重弹、重响、丢静音、浮框行跳变！**
  - **什么次序的数据会触发**：页面一直开着，某条矿上气体报警 `M1` 最初对上 `RT1`（`seen`/`snoozed`/`moment.id` 全记 `RT1`），随后 `M1` 又对上 `RT2`（`DbCollector.withDerived()` L675 取最晚开始，使 `M1.mergedFromId` 变为 `RT2`），或持续超 52 小时后 `RT1` 离开 `loadSince` 窗口（`M1.mergedFromId` 变为 `null`）。只要 `roots` 记着 `M1 → RT1` 就安然无恙；但一旦 `roots.size > 5000` 触发 `roots.clear()`，`rootId(M1)` 立刻变成 `RT2` 或 `M1` → `seen` 认不出 → 立刻重弹全屏横幅、连响 2 遍、原 10 分钟静音丢失、报警浮框标成“已恢复”并冒出“新来 1 条”！
  - **怎么改**：绝不整表 `clear()`；利用 `Map` 的插入序做简易 LRU（命中时 `delete` + `set` 移到队尾，超过 5000 时仅删队头最旧的 1000 条），确保所有活跃和近期的 `rootId` 永不被清。
  - **该补什么测试**：前端补 Vitest 单测（如 `alarmBaseline.test.js`），模拟塞满 5001 个旧 id 后，活跃交接报警的 `rootId` 保持不变。

- **低 · useAlarmMoment.js:59-78 · 问题：`watch(data)` 缺少 `{ immediate: true }`（对比 useAlarmSound.js:180 和 useStatNotice.js:52 都有）。** 当前 `Home.vue` 挂载时 `data` 为 `null` 尚无问题，但若后续路由复用或热更新时挂载已带非空 `data`，会漏掉首包基线而把第二包的新报警吞成基线。顺手补上 `{ immediate: true }` 即可。

- **已核查无问题**：
  - 正常“平台条 → 矿上条”交接（在修完后端第 1/7 问后）：`rootId` 平滑接管，不重弹、不重响、静音与浮框冻结行不断；
  - 断网恢复一次来多条：`useAlarmMoment` 挑最危险的弹 1 条 + “另有 N 矿报警”，`useAlarmSound` 合并为 1 次连响（念前 3 条 + “另有 N 处”）；
  - 停机补算一下补出几小时前的：`STAT` 超过 60 分钟被 `STAT_MAX_AGE_MS` 拦住不弹不念，60 分钟内的合并成 1 条短横幅念 1 遍；`REALTIME` 已结束的不进 `ongoing`（前提是修掉第 3 问补算中途透出 `active` 条的 P0 Bug）；
  - `useAlarmMoment`/`useAlarmSound`/`useStatNotice` 里的 `seen` 只存气体报警（日均几条，跑一年 <1 MB，不构成压力）。

---

### 10. 负担（10 秒实时 / 48 小时补算内存 / 前端挂机一整天 / 哪里最先撑不住）

**结论：平时 10 秒实时新增计算 <50 ms、48 小时补算峰值堆内存 <20 MB、前端挂机一天内存增长 <5 MB，正常态都绰绰有余；最先撑不住的是 `StatDetector` 在某矿发生无 `004` 批量测点故障时同步连续查 Oracle 日表堵死单线程 `collect-xj`，其次是凌晨 03:10 单连接 SQLite `VACUUM INTO` 堵死 `SessionGuardFilter`。**

1. **一轮实时（10 秒）在测点最多的库（新疆库有效测点 ~1,807、35 天报警 ~7,000～10,000 行）够不够**：
   - **常规轮次够用**：SQL 只是原 `SENSORS_SQL` 多 5 个标量列、执行计划不变；内存中 DbCollector.java:278 和 L787 虽然每轮各调了一次 `alarms.events()` 和 `mineLive()`（重复算一遍，可顺手复用），但对 1 万条记录总耗时仅 ~15～40 ms；SQLite 无新报警时不写、水位每 60 秒写 1 次（~1 ms）。远低于 10 秒。
   - **真正会把 10 秒冲穿的风险点（高）**：DbCollector.java:445 + StatDetector.java:186。`statsCycle()` 和 `realtimeCycle()` 共用同一个单线程 `collect-xj`。改版计划 L107 已查明夏阔坦 8 天有 **168 段无 `004` 的故障读数 0 踩下限**（日均 21 段）。若某分站掉线导致 20～40 个带下限测点同时故障且未报 `004`，一轮 `statsCycle()`（尤其重启后 `decided` 为空时，60 分钟 12 个段）会同步连续发起几十至数百次 `src.readings()`（单次实测 40～820 ms，超时 8 秒），直接独占 `collect-xj` 线程数十秒甚至数分钟，把 `realtimeCycle()` 饿死，页面直接变靛紫“滞后 / 中断”！
     - **怎么改**：① 利用内存已有且覆盖 90 分钟的 `StatusHistory`（目前 `StatDetector` 完全没用它！）做正向短路——若 `StatusHistory` 在 `[slotStart, slotEnd)` 已观测到 `ST_NOT_REAL` 故障位，直接排除、免查 Oracle 日表；② 给单轮 `detectStats` 加时间预算（如累计超过 6 秒就中止本轮剩余候选项，留到下一轮继续，绝不堵死 10 秒实时）。
   - 另外启动瞬间若多个测点同时挂着标校位且读数超限，DbCollector.java:533 `calibrationSince` 会同步逐个查日表，首轮可能略超 10 秒，随后缓存住不再查（可接受）。

2. **补算 48 小时的内存**：
   - `MonitorBackfill` 按 5 分钟一片流式回放，每片托管库（最大）约 2 万行 `Rows.Monitor`（临时内存 ~3～5 MB，片完即回收）；常驻 Map（`meta`/`latest`/`calRun`）按测点数 ≤1,800 条（~1 MB）；`next.execute` 异步排进采集线程无栈递归；远低于 `ReadSession.maxRows = 500,000` 和 JVM `-Xmx2g`。**内存完全扛得住**（真正要关注的是耗时：48 小时约 6～12 分钟，期间务必修掉第 3 问的幽灵上屏和 `gapStats` 占停实时）。

3. **页面开一整天**：
   - 前端 10 秒轮询 JSON 约 30～60 KB、立即 GC；`clipCache` 录音缓存封顶几 MB；`useNow` 与 `useAlarmSound` 每秒定时器很轻；`AlarmPopover` 2 分钟无操作自动关；**一整天完全稳定**。长挂 10～30 天最先出毛病的是第 9 问的 `roots.clear()` 行为问题（非 OOM）。

4. **哪里最先撑不住（按概率排序）**：
   1. **第一位**：`collect-xj` 单线程被 `StatDetector` 批量同步查 `src.readings()`（无 `004` 分站故障风暴）堵死，实时采集超时掉线；
   2. **第二位**：`LocalDb` 单连接池在凌晨 03:10 `VACUUM INTO`（随 180 天审计 + 永久 `derived_alarm` 增长）或外进程锁超过 10 秒，导致 `SessionGuardFilter` 查账号状态超时、`/api/screen` 偶发 500；
   3. **第三位**：长挂数周后前端 `alarmBaseline.js` 的 `roots.clear()` 打断活跃报警交接映射。

---

### 11. 改动清单

#### P0（部署前必须改）

1. DbCollector.java：`withDerived()` 在 `gap != null` 时不放出回放中的 `active` 记录，杜绝首次上线 0 点补算把历史报警推上大屏炸红晕响语音；补 `MonitorBackfillTest`。
2. RealtimeDetector.java：`resume` 增加 `d.dir == dir && d.unmatched()`，堵住跨方向 10 秒震荡和已 `MERGED` 条复活吞真报警；补 `RealtimeDetectorTest` + `HandoverTest`。
3. RealtimeDetector.java：补算跳过判断改用 `s.valueTime()` 且用 `<= max(d.lastSeen, d.end)`（活跃条遇旧读数只判离线/陈旧不拿旧值关单），堵住多测点 `sweep` 误杀和 `SENSOR_FAULT`/`MINE_OFFLINE` 断点重开重复条；补 `SeamTest`。
4. AlarmEvent.java & RealtimeDetector.java：未结束的 `until(now)` 取 `max(now, start/lastSeen)`，`coveredByYcbj` 对未结束矿上报直接认覆盖、L350 确认矿上已结束才 `YCBJ_ENDED`，防矿时钟快 >90 秒（哈密已 +79 秒）误判重复和假 `UNREPORTED`；补 `RealtimeDetectorTest`。
5. RealtimeDetector.java & DbCollector.java：重启兜底与 `lateMerge` 均改为排除 `e.ended() && e.until(now).isBefore(d.start.minus(ycbjEndSlack))`（`lateMerge` 改区间重叠），防短矿上报结束后另开的平台条被重启或对账误合并丢掉；补 `SeamTest`。
6. RealtimeDetector.java：`MINE_OFFLINE`/`SENSOR_REMOVED` 清 `statusRun`，并记录非恢复收尾的 `lastSeen` 防止恢复时凭同一帧旧读数撞 `event_uid` 覆写已关闭 SQLite 行；补 `RealtimeDetectorTest`。
7. StatDetector.java & DbCollector.java & DerivedAlarmStore.java：`recent`/`nearby`/`overlapping` 过滤掉 `MERGED`/`LATE_MERGED` 且 `HIGH`/`LOW` 不互相吞并，防新未报统计尖峰被隐藏旧条或异向条吞掉；补 `StatDetectorTest` + `SeamTest`。
8. DbCollector.java：`realtimeCycle` 仅在 `r.alarmChanges() != null` 时跑 `detect`，`statsCycle` 在报警增量失败/滞后时跳过 `detectStats`，`detectStats` 补 `!restored` 检查；补 `SeamTest`。
9. DerivedAlarmStore.java：事务提交成功后再回写 `d.id`，遇 `DataIntegrityViolationException` 降级逐条保存并隔离毒丸行，防一条坏数据永久锁死整库落盘与水位；补 `DerivedAlarmStoreTest`。
10. ScreenProjector.java：`alarms()` 截断前 40 条已结束行后保底追加近 60 分钟内未报的 `STAT` 甲烷/CO 超限，防高峰期被挤出导致前端漏弹漏响；补 `ScreenProjectorTest`。
11. Incidents.java：`worse()` 只纳入 `VALUE_TYPES` 且与 `main.low()` 一致的事件，防 `003` 的 `MAX_VALUE = 0` 篡改下限报警最低读数；补 `IncidentsTest`。

#### P1（部署后第一周）

1. DbCollector.java & OracleSource.java：单矿从离线恢复后延迟 5 分钟触发单矿补算（局部 `MonitorBackfill` + 单矿 `stats` 顺带补曲线），堵住单矿断传 50 分钟～数小时整批补传的漏判；补 `MonitorBackfillTest`。
2. RealtimeDetector.java、StatDetector.java、DbCollector.java、SnapshotBuilder.java：屏蔽/匹配矿上报只认 `001`/`002`、排除 `003`，平台判出的 `001` 与矿上 `003` 合成 `超限·馈电异常`；补 `RealtimeDetectorTest` + `LiveAlarmTest`。
3. DbCollector.java：把 `gapStats` 从 `gap` 中拆出独立执行不暂停实时判定，并单独保存最早的 `gapStatsFrom` 防中途失败重试漏前半段统计；补 `MonitorBackfillTest`。
4. DbCollector.java & StatDetector.java：对 `StatusHistory` 已见确定故障位的段短路免查 Oracle 日表，并给单轮 `detectStats` 加 6 秒时间预算，防夏阔坦类无 `004` 批量故障堵死采集线程；补 `StatDetectorTest`。
5. RealtimeDetector.java：把 `open.get` 提到入口前使属性变更按 `RULE_CHANGED` 收尾（防永久卡死），且 `notReal` 不再盲信可能卡死的 `s.warn()`；补 `RealtimeDetectorTest` + `LiveAlarmTest`。
6. DerivedAlarmStore.java & DbCollector.java：老记录补峰值走单独 `updatePeak` 或在 `UPSERT` 禁止已合并态回退，`lateMerge` 写库成功后再改内存对象；补 `SeamTest`。
7. alarmBaseline.js：将 `roots.clear()` 改为 LRU/FIFO 淘汰最旧 1000 条，防长挂机清空活跃交接映射；补前端单测。

#### P2（以后）

1. DerivedAlarmStore.java & DbCollector.java：`loadSince` 加 `OR end_ms >= ?`、`withDerived` 加 `end >= from`，让持续超 52 小时刚恢复的平台报警也进“最近恢复”；补 `DerivedAlarmFlowTest`。
2. Incidents.java：`absorbed` 保留原事件对象，当同秒 `001` 并入进行中导致 `done` 为空时放回被吸走的 `004` 单独成行，且合成行 `end` 纳入被吸事件结束时间；补 `IncidentsTest`。
3. SnapshotBuilder.java & RealtimeDetector.java：`platformLive` 把 `!online(s, now)` 计入 `readingLost`，`lowLine` 校验 `dis < alarmMax`（并查库核对 `DIS_ALARM_MIN`）；补 `LiveAlarmTest` + `RealtimeDetectorTest`。
4. DailyJobs.java & AccountStatusCache.java & OracleDbs.java：`VACUUM INTO` 打耗时日志、`AccountStatusCache` 查库超时短时降级旧缓存、12-31 晚多刷一次表名单防跨年 00:00～00:01 报 `MISSING_TABLE`；补 `DailyJobsTest`。
5. useAlarmMoment.js：`watch(data)` 补 `{ immediate: true }`；同时择机查库确认 3 件小事：① 跨日 23:59～00:01 时钟快矿写入哪天 `SENSOR_MONITOR`；② 12-12 玉华断传恢复时三类文件补传的入库先后与总耗时；③ `SENSOR_STATISTIC` <1% 缺 `MAXTIME`/`MINTIME` 的行有无超限。

---

## Claude 核对（12-12 00:30）

**办法**：照它说的次序逐条写测试（`Round15Test`，方法名 nXX 就是下面的序号），先不动正式代码跑一遍——最初写的 26 条里 25 条当场复现（n22 第一次造的故障不对，换成"写到一半磁盘满"后核实），连同用户同一天定的哈密标校一起改，改完全过；后端 342 个（5 个连真库的平时跳过）；再把 35 处改动单独改坏，都抓得到（先漏了 6 处：2 处是多写的判断、删了，4 处是测试没测到、补了）。

**真库核对**（只读，12-12）：`WARN_STATUS` 卡在断线 / 基站类的测点此刻 0 个；下限解除值填得比上限还大的 0 个；值类型、读数时间是空的 0 个；12-11 0～6 点统计里缺极值时刻的 0 行；跨零点的读数：只有郭家河有 65 条 12-12 的写进了 12-11 的日表（一天几十万条里），别的矿没有。

## Claude 事先看到的

按问题号：
- 4 写本机库：一批一个事务，一条违反约束（现在想不出哪条会，`close` 已经夹住结束不早于开始）整批每轮都失败，这个库从此一条都写不进去，只在日志里有 WARN。建议：整批失败后逐条写，单条失败的记 ERROR、跳过。P1。`save` 里事务回滚后 `d.id` 已经填了，影响很小。
- 5 断传后整批补传：断 60 分钟以内统计能看到（回看按标的开始时间 60 分钟，断 50 分钟的贴边）；3 小时的中间段实时、统计都看不到，真漏。建议：矿从离线恢复时，对这个矿按日表补算离线那段（现成的 `MonitorBackfill` 加矿过滤）+ 统计从离线开始回看。P1（矿上 YCBJ 报了的照样看得到，漏的只是"矿上没报 + 断传"两样凑一起）。
- 6 矿上报着 002 / 003 时读数超限：`coveredByYcbj` 不看类型，当作矿上已经报着，不另判。是口径，问用户；倾向另判（超限比馈电异常重，响不响、红不红都看超限）。没真发生过，P1。
- 1 同一测点同一读数时间，关了又开，uid 会一样（断线记录先到又撤掉那种）：本机库里一会儿结束一会儿进行中，下一分钟自己改回来。P2。
- 9 `rootId` 的表只增不减，开一天几百条，不要紧。
- 10 新疆库补算最慢（从 Mac 取一天 6 分钟），部署在同一台机器上会快。

## 逐条对照

| # | 问题 | 核对 | 怎么办 |
|---|---|---|---|
| 1、2 | 状态位判的 / 超上限的刚恢复，3 分钟内换个方向又超，接着原来那条，来回开关 | 属实 | 改：方向一样才接着 |
| 3 | 已经对上矿上的那条刚恢复又超，接上去还是隐藏的 | 属实（实时里空 10 秒、补算里会整条丢） | 改：对上了的不接，另开 |
| 4 | 矿的钟比库快 90 秒以上，进行中的当成没盖住 | 属实（现在最快的哈密 79 秒，还没到） | 改：没结束的就是正报着，不拿库的"现在"比 |
| 5、6、7 | 矿离线、测点闪失恢复时拿同一条旧读数重开，编号和收了尾的一样、互相覆盖 | 属实（Claude 事先只看到一半） | 改：同一条读数不重开；离线时状态位从头数。**没照它加"时间往回走也不判"**——矿上把钟往回拨一小时的话，这一小时的真超限都会漏 |
| 8 | 报着的时候测点改了类型等，永远停在进行中 | 属实 | 改：按"报警值取消"收尾 |
| 9 | 报警状态卡在断线上，真超限判不出 | 属实，此刻真库 0 个 | 改：断线只看状态位和报警记录 |
| 10、11 | 矿上短报警结束后另开的那条，重启或对账时被并回去丢了；漏传的长报警补传了又对不上 | 属实（3.12a 刚加的那条规则有空子） | 改：按"结束得早不早"认；孤儿当它在开始那一刻结束 |
| 12、13 | 统计判出的并进隐藏的那条、或方向相反的那条，丢了 | 属实 | 改 |
| 14 | 报警增量取不到时照样判 | 一半属实 | 统计：照它改，先不判。**实时：没照它停**——读数超着、矿上报没报又不知道，这时候更得看得见；改成照判、上屏，只是先不说"矿上没传"，报警恢复后再对 |
| 15 | 晚写回来的旧对象把"对上了"改回去 | 属实（要两处故障碰在一起） | 改 |
| 16 | 补算回放到一半的历史报警上了屏、会响 | **属实，部署当天就会碰到** | 改：补完再上屏（出错等着重试时也一样） |
| 17、18 | 补算拿停机前的旧读数收掉正在报的；刚收尾的又开一条 | 属实 | 改 |
| 19、20 | 补统计时实时停着；补到一半重试，前半段统计没人补 | 属实 | 改：日表补完实时马上接着判，统计在后面补，总从最早那里补 |
| 21、22 | 一条坏记录让整个库什么都写不进去；没写成的留着假编号 | 属实（和 Claude 事先看到的一样） | 改 |
| 23 | 平台判的持续两天多，一恢复就从列表没了 | 属实 | 改 |
| 24 | 馈电异常的 0 把氧气最低读数改成 0 | 属实 | 改 |
| 25 | 同一时刻的断线凭空没了 | 属实 | 改 |
| 26 | 已结束只给 40 条，统计补检的甲烷 / CO 会被挤掉、不念 | 属实 | 改：一小时内的保底给 |
| 27 | 读数半小时没更新，页面还当此刻读数 | 属实 | 改，矿上报的也一起 |
| 28 | 一个分站掉线几十个测点一起查日表，堵住实时 | 说得对，没真发生过 | 改：内存里看到过故障位的不查；一轮最多查 6 秒，剩下的下一轮 |
| 29 | 前端认"同一条报警"的表满 5000 整张清掉，会重弹重响 | 属实（Claude 事先以为不要紧，看漏了） | 改：只丢最久没用到的 |
| 30 | 本机库还没接回来就先判统计 | 属实 | 改 |
| 31 | 单矿断传后整批补传，中间的看不到 | 属实（和 Claude 事先看到的一样） | 部署后第一周做（P1），记进计划 |
| 32 | 矿上只报着 003 / 002 时读数超限不另判 | 属实，没真发生过 | 用户 12-12 定：003 要另判、002 不用；已改（`FeedAnomalyTest`） |
| 33 | 下限解除值填反了永远不恢复 | 代码是这样，真库 0 个 | 不改 |
| 34 | 对账写库失败时内存先改了 | 属实，但内存里那个是对的，下次对账库里也补上 | 不改 |
| 35 | 统计先判、实时后判的同一次算两条原始条数 | 属实，今日报警照样一次 | 不改 |
| 36 | 凌晨备份占住本机库、跨年那一分钟找不到表、跨零点写错天的日表 | 属实，都会自己好 | 以后（P2），记进计划；12-31 前看一眼跨年那条 |
| 37 | 报警时刻的监听补 immediate | 现在没影响 | 不改 |

## 用户的决定

- 12-12 00:13：哈密能源的标校记录结束后 4 分钟内，实时超限当标校残留（和报警结束后的放宽用同一个设置 `mine-end-slack`，哈密的延迟修好后一起去掉）
- 12-12 01:57：#32 矿上同一测点只报着**馈电异常 003** 时，读数超了报警值平台另报一条超限（照 Gemini 和 Claude 的建议：馈电异常能挂好几天，挂着的时候真超限页面上只有旧的"馈电异常"，不响、峰值也留不下）；只报着**断电 002** 的不用

## 要用户定的

没有了（#32 已定）。

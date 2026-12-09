# 第七轮 Gemini 评审（2026-12-09 晚，传感器在线板块、报警声音和语音、小曲线提示）

提示词：`评审-第七轮-提问.md`。Claude 的核对和逐条对照见文末（对照完补上）。

## Gemini 回复原文

Analyzed 评审-第七轮-提问.md:L1-51
Analyzed 1-首页.png
Analyzed 2-玉华离线-悬停局扇.png
Analyzed 3-报警时刻-静音按钮.png
Analyzed 改版计划.md:L1-526
Analyzed 改版计划.md:L1-526
Analyzed SensorBand.vue:L1-88
Analyzed LayoutA.vue:L1-300
Analyzed useAlarmSound.js:L1-117
Analyzed sound.js:L1-172
Analyzed TopBar.vue:L1-151
Analyzed AlarmMoment.vue:L1-132
Analyzed App.vue:L1-195
Analyzed PatrolCard.vue:L1-172
Analyzed screen.js:L1-514
Analyzed realData.js:L1-27
Analyzed dict.js:L1-41
Analyzed mines.js:L1-38
Analyzed useAlarmMoment.js:L1-102
Analyzed AlarmFeed.vue:L1-129
Analyzed MapLegend.vue:L1-30
Analyzed ScsInset.vue:L1-52
Analyzed KpiRow.vue:L1-106
Analyzed echarts.js:L1-39
Analyzed alarmText.js:L1-21
Analyzed RegionRows.vue:L1-62
Analyzed MineRoster.vue:L1-129
Analyzed MapTip.vue:L1-114
Analyzed useNow.js:L1-10
Analyzed TrendChart.vue:L1-88
Analyzed MapTags.vue:L1-193
Analyzed useIntro.js:L1-61
Analyzed format.js:L1-24

以下按你提的 4 个问题逐项给明确判断和具体改法，最后附分类表。结论基于三张截图、改版计划和对应源码核对。

---

### 1. 传感器在线板块

#### ① 领导要的“实际在线数量”，口径理解差了一层（核心业务漏洞）
- **判断**：**不完全对，存在明显业务口径偏差。**
  - 按 `煤安监办〔2019〕42号`，井下某个传感器**断线/故障**或**分站通讯中断**时，矿端上传软件照样每 20 秒往 CDSS 写一条带最新时间的记录（只是 `SENSOR_STATUS10` 标了断线/故障位，`WARN_STATUS` 写 `004`/`006`）。
  - 如果只看“近 30 分钟有数据”，就会出现右边“实时报警”正挂着 `甲烷断线` 或 `基站不通`，底下板块却显示 `甲烷 493/493` 全在线——**煤矿分管安全的领导一眼就能挑出毛病**。
  - 此外，矿井离线口径是 **5 分钟**（[mines.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/config/mines.js#L38)），传感器在线口径是 **30 分钟**，断网第 6～29 分钟两处口径会打架。
- **改法**：
  - 后端真数据口径明确为：**所属矿井在线（5 分钟内有上传）且该测点近 30 分钟有数据，且排除当前断线/故障/分站不通状态**（`SENSOR_STATUS10` 非断线/故障/分站故障位，或 `WARN_STATUS` 不为 `004/006`）；**注意：超限 `001`、断电 `002`、标校 `007` 算在线，不能排除**。
  - **演示数据现存穿帮（截图 2 里已暴露）**：看 `2-玉华离线-悬停局扇.png`，玉华离线后底部 7 类全变橙，但顶部 KPI 还是 `99.7%（3,892/3,905）`、左翼托管还是 `98.6%`！原因是 [screen.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/mock/screen.js#L372) 里 `sensorsOnline` 没在矿离线时清零。**部署前必须改为** `sensorsOnline: offline ? 0 : sensorsOnline`。

#### ② 领导明天大概率会追问的 4 个问题 & 对应改法
1. **“上面写 3,905 个测点，下面 7 类加起来才 1,982 个，另外近 2,000 个呢？”**
   - **改法**：[SensorBand.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/SensorBand.vue#L7-L8) 标题从 `传感器在线` 改为 **`重点传感器在线`**；副标题改为 **`重点 7 类 · 在线/总数 · 悬停看各矿`**（把 `近 30 分钟有正常数据算在线` 放到副标题 `title` 悬停里，既精简又对得上总数）。
2. **“张双楼怎么设备开停是 0、氧气只有 1 个？”**
   - 截图 1 里 `设备开停` 下写着 `徐州 0`（灰色），外观格式和“全掉线变成 0”太接近。
   - **改法**：[SensorBand.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/SensorBand.vue#L15) 当 `!r.total` 时显示 **`—`**（即 `徐州 —`）而不是 `徐州 0`；悬停明细 [SensorBand.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/SensorBand.vue#L22) 当 `!m.total` 时显示 **`未接入`**（灰色），避免把“未配置”误读成“掉线”；当某矿离线时，明细里矿名后带 **`（离线）`**（如 `玉华（离线） 0/12`）。
3. **“托管变橙了只写 `托管 50`，托管一共多少个？”**
   - **改法**：底条空间不够放 `50/85`，但在悬停明细的片区分组标题 `.pg`（[SensorBand.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/SensorBand.vue#L20)）右侧补上片区小计 **`在线/总数`**（有不在线变橙，如 `托管矿井   12/24`），不占额外高度。
4. **“分站在线情况呢？掉线的那几个测点具体是哪里的？”**
   - **判断**：**不要**把分站塞成第 8 格（7 格已经很挤）。
   - **改法**：接真数据时，在 `SensorBand` 标题栏右侧放一个紧凑指标 **`分站 326/326`**（有分站不通变橙、悬停看各矿分站在线/总数；[screen.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/mock/screen.js#L468) 已有 `kpi.stations`）。“具体是哪几个测点离线”留在第三阶段单矿页 D 解决，点击 `SensorBand` 某一格直接跳单矿页并预筛选“该类 + 离线/故障”，当前阶段不加空点击。

#### ③ 位置和样子的问题（截图 1、2 实测）
1. **图例明显偏左**：`SensorBand` 中心在 `x = 894px`，而 [MapLegend.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/MapLegend.vue#L17) 还停在旧位置 `left: 760px`（截图 1 肉眼可见歪在 `氧气/温度` 下方）。
2. **海南岛底边从板块底下露出一截、台湾南端被压**：截图 1 中 `局部通风机/主通风机` 底边下方能看到海南岛发光轮廓探出头。
3. **Windows 微软雅黑下 `一氧化碳` 格子的片区数字快撞车了**：每格内宽仅 `105.7px`，`新疆 294 陕甘 172` 在 Mac 截图里已几乎贴边，换到领导电脑 Windows Edge（微软雅黑字形略宽）会溢出或贴到右侧竖分割线。
4. **首末两格悬停弹框越界**：[SensorBand.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/SensorBand.vue#L68-L71) `.pop` 宽 `220px` 居中弹出，悬停第 1 格 `甲烷` 时弹框左缘伸到 `x=407px`，压到左翼巡视卡（`x=412px`）；悬停第 7 格 `设备开停` 时右缘伸出板块。
- **具体改法**：
  - [LayoutA.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/layouts/LayoutA.vue#L223)：`.sband` 改为 `left: 432px; width: 916px; bottom: 44px;`（下移 16px 既让出台湾主体，又完整收住海南底边不露半截，且和南海小框底边 `1030px` 对齐）。
  - [MapLegend.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/MapLegend.vue#L17-L18)：改为 `left: 890px; bottom: 16px;`（与 `SensorBand` 正中对齐）。
  - [SensorBand.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/SensorBand.vue#L53-L62)：`.cell` 改 `padding: 2px 7px 0;`（内宽增到 `114px`），`.rg` 去掉名字与数字间的文本空格、改 `.rg b { margin-left: 3px; }`，确保 Windows 微软雅黑下至少有 `7px` 余量；同时给 `.sband` 补上 `LITE` 模式下关闭 `backdrop-filter`。
  - [SensorBand.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/SensorBand.vue#L67-L79)：加 `.cell:first-child .pop { left: 0; transform: none; }` 和 `.cell:last-child .pop { left: auto; right: 0; transform: none; }`。

#### ④ `1004` 归类规则有 4 个实打实的漏洞（在 [realData.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/mock/realData.js#L6) 里已能看到铁证）
1. **漏了煤矿高频简称 `局通`**：[realData.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/mock/realData.js#L6) 里夏阔坦、赛尔六矿、郭家河全部用 `局通`（如 `局通工作一级`），现规则没收 `局通`。
2. **会把地面主通风机错归进局部通风机**：现规则把 `1004` 里含 `主扇、主风机` 的一律算局扇，若某矿把地面主扇误填成 `1004`，会归错类。
3. **排除词漏了地点前缀设备**：若 `1004` 里出现 `主扇房水泵`、`局扇馈电`、`备风机3.0闭锁`、`空压机`，因名字含 `主扇/局扇/风机` 会被误算成局扇。
4. **“其余 `1004` 算设备开停”混进了风筒和馈电**：[realData.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/mock/realData.js#L6) 里**森泰把风筒**（`9304回风巷掘进面风筒`）、**赛尔六矿把馈电**（`A4301采面-回风巷馈电`）填成了 `1004`，现在全被算进 `设备开停` 了。
5. **顺带一处关联隐患**：[dict.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/config/dict.js#L40) 把 `0044` 全局当甲烷——将来若有别的矿按国标接了 `0044 氨气`，会被误算甲烷甚至误报瓦斯超限！
- **改法**（第二阶段写后端外置规则时严格执行）：
  - `1004` 分三步走：① 含 `主要通风机、主通风机` 或（含 `主扇、主风机` 且含 `地面、风井、抽风机房、扇风机房`）且不含排除词 → **主通风机**；② 含 `局部通风、局通、局扇、主扇、备扇、主风机、备风机、对旋风机` 且不含 `压风机、空压机、水泵、馈电、断电、闭锁、风门、风筒、除尘、地面、风井` → **局部通风机**；③ 其余 `1004` 再**剔除含 `风筒、风门、馈电、断电、闭锁` 的测点**后，才算 **设备开停**。
  - `温度 (0003)` 同样加排除词 `管道、管路、抽采、抽放、轴承、电机、油温`；`0044 → 甲烷` 仅限托管库或名称含 `甲烷/瓦斯` 的测点。

---

### 2. 报警声音和语音

#### ① 漏掉的场景（6 个场景逐一给方案）
1. **多矿 / 多测点同时超限**：[useAlarmSound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmSound.js#L45) 没做危险度排序，直接按开始时间 `slice(0, 3)`。如果先来 1 条致命的**甲烷超限**、后来了 3 条轻微 **CO 25ppm**，甲烷会被挤进 `另有 1 处` 念不到！
   - **改法**：`sayText` 前对 `ringing` 排序：**甲烷类最优先 → 主通风机停 → CO 超限**，同类按超限倍数 `value / (alarmValue || 1)` 从高到低排。
2. **超限持续很久 + 静音期间恶化**：新安 CO 超限 28ppm 点了静音 10 分钟，如果 3 分钟后飙到 280ppm（或甲烷从 0.8% 飙到 1.8%），当前逻辑会一直哑巴 7 分钟，在煤矿安全里不可接受。
   - **改法**：`snoozed` 存 `{ until, value }`；若静音期间某条报警读数**涨到静音时的 2 倍以上，或突破高危红线（甲烷 ≥ 1.5%、CO ≥ 100ppm 且高于静音时读数）**，立刻清除该条静音并重响播报。
3. **夜里没人看 / 演示期关声音遗留到上线**：[App.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/App.vue#L96) 用同一个 `aqjk-sound` 记住开关。领导看演示嫌吵关了声音，以后切真数据上线后会继续默默关着！
   - **改法**：`localStorage` 键名拆成 `USE_MOCK ? 'aqjk-sound-demo' : 'aqjk-sound'`，演示版和正式版互不污染。夜里没人看时单次超限 15 分钟自动结束停响，不用另做夜间静音时段（夜班井下一样生产，不能自动静音）。
4. **页面在后台（切去回邮件 / 最小化）**：Edge 会把静默后台标签页限频甚至**休眠（Sleeping Tabs）**，10 秒轮询停掉、语音被暂停，切回来时可能卡着旧语音。
   - **改法**：在 [App.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/App.vue#L119) 监听 `document.visibilitychange`，切回前台立刻调 `load()`；在 [useAlarmSound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmSound.js#L89) 切回前台时若已无 `ringing` 立刻 `stopSpeak()`。**部署清单里必须让 IT 给领导电脑 Edge 配两条策略**：`AutoplayAllowlist` + **“从不使这些网站进入休眠状态”**加入 `10.208.128.4`。
5. **开了多个页面（领导重复点收藏夹极常见）**：现在开 2 个标签页会**双声道回声重叠播报**，且在标签页 A 点“静音 10 分钟”，标签页 B 照样响。
   - **改法**：用原生 `BroadcastChannel('aqjk-sound')`（30 行代码，内网零依赖）：① 静音操作和总开关切换同步到所有同源标签页；② 用时间戳心跳选 1 个主发声页（优先当前可见标签页），其余页面只做视觉联动不出声。
6. **刚打开页面**：[useAlarmSound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmSound.js#L55) 初始 `lastRing = 0`，若浏览器已允许自动播放（如刷新或配了策略），`tick` 在开页 **1 秒后**就出声——此时 2.8 秒入场动画还没播完，面板还没滑出来！
   - **改法**：[useAlarmSound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmSound.js#L89) 传入 `introReady`（`intro.phase === 'done'`），页面入场动画走完（约 2.8 秒）再允许首响。

#### ② 间隔、静音时长、音色、音量
- **连响 2 次的间隔 `12000ms`（[useAlarmSound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmSound.js#L17)）**：**必须改！** 一次 33 字中文语音（加上晓晓 1～2 秒联网首字延迟）要念 9～11 秒，2～3 条并报要念 **18～25 秒**；写死 12 秒必然导致第 2 遍 880Hz 警笛直接压在第 1 遍语音上，随后 `ss.cancel()` 把第 2、3 条报警生生掐断！
  - **改法**：`speak(text, { onDone })` 透出播报结束回调，第 2 次连响改为 **第 1 次语音播完后隔 3 秒再响**（同时设 25 秒兜底，防止 `onend` 丢失）。
- **重复提醒间隔 `2 分钟`**：对领导办公室电脑偏密（新安放炮 15 分钟响 7 次，容易逼用户关总开关）。**改为 `3 分钟`**（`REPEAT_MS = 3 * 60000`）。
- **静音时长 `10 分钟`**：**合适，不用改**（正好盖过单次放炮炮烟，且有上述“读数飙升破静音”兜底）。
- **音色与音量（[sound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/utils/sound.js#L33-L42)）**：5 声完全相同的 `880Hz` 三角波 + 增益 `0.55` 在笔记本喇叭上很尖锐，而且响度比 `u.volume = 1` 的人声大 2～3 倍（调小系统音量后语音会听不清）。
  - **改法**：增益降到 **`0.30`**；频率改成高低双音 3+2 节奏 **`[660, 660, 880, 660, 880]`**；提示音结束后到语音的间隔从 `1500ms` 改为 **`1800ms`**（提示音 1.34 秒结束，留出 0.46 秒干净气口）。

#### ③ 语音文本与念法的 5 个实测坑（拿 [realData.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/mock/realData.js#L6) 真实测点名套出来的）
1. **气体名去不干净、会结巴重复**：`2207工作面T2高低浓瓦斯`、`1312综放工作面进风流甲烷传感器11-T3`、`皮带机尾一氧化碳2-Y5-2`、`-500m-290m3#回风巷一氧化碳C`、`9304回风巷掘进面甲烷T1` 都不匹配现有末尾正则，会念成“……一氧化碳2减Y5杠2，一氧化碳超限”“……高低浓瓦斯，甲烷超限”。
2. **中文字之间的 `-` 会被念成“减”**：如 `52110工作面-回风隅角T0甲烷`，`井下其他-+700充电硐室`。
3. **4 位编号加空格在 Windows `Huihui` 上不可靠**：`5 2 1 1 1` 在晓晓上能逐位念，但在部分本机语音里会忽略空格照样念成“五万两千一百一十一”。
4. **矿名太短不带“矿”字**：光听语音“注意，新安，一采区……”“注意，哈密，……”，不看屏幕容易听成地名。
5. **缺空值保护**：若真库异常记录里 `a.value == null`，会直接念出 `"null ppm"` 或 `"百分之undefined"`。
- **改法**（[useAlarmSound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmSound.js#L22-L40)）：
  - `spoken(addr)` 改为：
    1. 去前缀 `.replace(/^井下其他[-—]?/, '')`；
    2. 去气体词（不限末尾，保留 T1/T2 等位号）：`.replace(/(高低浓|激光|无线)?(一氧化碳|CO|甲烷|瓦斯)(传感器)?/gi, '')`；
    3. 标高和符号处理后，把中文间的 `-` 换逗号：`.replace(/([\u4e00-\u9fa5])-(?=[\u4e00-\u9fa5])/g, '$1，')`；
    4. 4 位以上编号直接转中文数字（`52111` → `五二一一一`），晓晓、Huihui、Tingting 100% 统一逐位念。
  - `sayText` 矿名统一处理为 `a.mineName.endsWith('矿') ? a.mineName : a.mineName + '矿'`；读数加 `a.value != null` 判空并补“当前”（如 `当前 77 ppm` / `当前百分之 1.2`）；若走本机语音兜底，把 `ppm` 换成 `P P M` 或 `百万分之 ${a.value}` 避免拖长音。

#### ④ 只给甲烷、CO 超限出声对不对？还应加哪类？
- **判断**：**基本对，但漏了两类频次极低、属于煤矿安全最高红线的报警**：
  1. **甲烷断电（`002`）与甲烷馈电异常（`003`）**：30 天数据里甲烷断电 0 条、甲烷馈电异常仅十几条（两天不到一条），完全不吵；但瓦斯超限断电和“该断电没断开（馈电异常）”比普通超限更危险，属于重大事故隐患，**必须出声**。
  2. **主通风机停（`001`/`002` + `1010`）**：30 天全集团仅 5 条（一周约 1 次，不会扰民），但主扇停风是全矿级重大险情，**应该出声**（语音念 `主通风机停`）。
  - **明确不加**：局部通风机停（`1001`，日均近百条）、风筒/风门（日均几十条）、烟雾（`1008`，30 天 105 条且中位时长仅 7～27 秒，多为瞬时误报）、氧气/温度超限（几乎为 0 或井口气温）。
- **改法**：新增 `isVoiceAlarm(a)`（涵盖上述三类，并在 `sayText` 区分 `甲烷超限 / 甲烷断电 / 甲烷馈电异常 / 一氧化碳超限 / 主通风机停`），[dict.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/config/dict.js#L41) 的 `isGasOver` 也把甲烷 `002`/`003` 纳入报警时刻。

#### ⑤ 用微软在线“晓晓”的风险
1. **国企安全生产数据外发合规风险（最大隐患）**：接真数据后，每次播报都会把**真实矿名、采掘工作面名称、实时瓦斯/CO 浓度明文发到微软公网服务器**。演示期无妨，**正式上线前一旦被信息中心或安全审计问起，过不了关**。
2. **内网/断外网白等 8 秒**：领导电脑或指挥大屏若连不上微软语音接口，每次超限要冷场整整 8 秒才切本机语音，且每 10 分钟重等一次。
3. **仅 Edge 可用、无 SLA 保障**：Chrome 无晓晓；Edge 免费在线语音偶发首句丢字或断连。
- **改法**：
  - **演示阶段（部署前）**：保留默认晓晓，但把超时兜底从 `8000ms` 缩到 **`3500ms`**（[sound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/utils/sound.js#L146)）。
  - **第二阶段切真数据时**：彻底停用公网微软 TTS，改为**后端内网离线 TTS**（Spring Boot 集成轻量离线模型如 `sherpa-onnx` 中文 VITS，几十 MB、CPU 合成 0.2 秒返回 WAV 给前端 `<audio>` 播），彻底解决外发合规、跨浏览器差异和 Chromium `speechSynthesis` 顽疾；如果暂时不做后端 TTS，则真数据默认 `?voice=local` 走 Windows 本机 `Huihui/Yaoyao`。

---

### 3. 巡视卡小曲线提示和其余地方

1. **巡视卡小曲线标题在 Windows 下会撞车（截图 3 已贴边）**：看 `3-报警时刻-静音按钮.png` 左下角新安矿，`近 24 小时 CO 最高值（每小时）` 与 `峰值 232 ppm · 昨天 22时` 在 `344px` 内只剩 ~9px，到 Windows 微软雅黑下必然撞在一起。
   - **改法**：[PatrolCard.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/PatrolCard.vue#L28) 左侧文案精简为 `近 24 小时{{ curve.name }}最高`（去掉 `值（每小时）`，[PatrolCard.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/PatrolCard.vue#L78) 把 `' CO '` 改 `'CO'`）。
2. **小曲线悬停细节与空值/0 值问题**（[PatrolCard.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/PatrolCard.vue#L61-L117)）：
   - 没有悬停圆点（`symbol: 'none'`），46px 矮图里不好对准点位 → 改 `symbol: 'circle', symbolSize: 5, showSymbol: false`。
   - CO 提示框 `· 报警值 24` 少了单位 → 补成 `· 报警值 ${am} ppm`。
   - 全 24 小时都是 `0` 时，显示 `峰值 0.00 % · 19时` 很怪 → `v === 0` 时不显示 `· XX时`，只显示 `峰值 0.00 %`。
   - `hourOf()` 用的是浏览器本地时间 `new Date()`，和服务端时间跨整点差 1 分钟就会错 1 小时 → 改用 `data.updateTime` 推算基准整点（或由后端直接随数组给小时标签）。
   - 遇到缺失小时 `null` 时，`Number(null).toFixed(2)` 会谎报成 `0.00 %`，CO 会打印 `null ppm` → `v == null` 显示 `无数据`，算峰值时过滤 `null`。
   - 超限判断写的是 `alarm != null`，若某测点库里 `ALARM_MAX = 0` 会把 0 读数标红 → [PatrolCard.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/PatrolCard.vue#L61)（含 L76/L105/L115）和 [MineRoster.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/MineRoster.vue#L36) 统一改为 `alarm > 0`。
3. **顶栏声音区域布局与样式不协调（截图 1、2、3）**：
   - 未解锁声音时同时显示 `点一下页面才能出声` 和粉色实心 `[静音 10 分钟]`——此时根本没出声，还塞了 3 个声音控件，且实心粉块与全屏“半透底+细边”风格冲突。
   - **改法**：[TopBar.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/TopBar.vue#L21-L22) 未解锁（`!audioReady`）时**隐藏** `静音 10 分钟`（本来也没响）；`.mute` 样式改为半透红底 + 细边（`background: rgba(255, 61, 87, 0.24); border: 1px solid rgba(255, 107, 127, 0.75); color: #ffd6dc;`），与实时报警和横幅一致。
4. **横幅宽度溢出 + 静音按钮提示文案不一致（[AlarmMoment.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/AlarmMoment.vue#L17-L94)）**：
   - 当长地址 + `另有 N 矿超限` + `静音 10 分钟` + `定位查看` 同时出现时，`.banner` 总宽超过 `1110px`，超过两翼间距 `1076px` 会压到左右面板 → 给 `.banner` 加 `max-width: 1040px;`，`.addr` 改为 `flex: 0 1 220px; max-width: 220px;`，`.cap` 改为只写 `另有 N 矿超限`（具体矿名放 `title`）。
   - 横幅静音按钮 `title` 写的是“**这条报警**静音 10 分钟”，实际调用 `snd.snooze()` 会静音此刻所有在响的超限 → 文案改为 `当前在响的超限报警静音 10 分钟，期间新来的照常响`。

---

### 4. 代码里的 Bug 和边界情况

按严重度列出 7 个确认存在的真实 Bug：

1. **`stopSpeak()` 关不掉排队中的语音和 8 秒兜底定时器**（[sound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/utils/sound.js#L146-L172)）
   - 点“静音 10 分钟”或关总开关后：① `setTimeout(go, 150)` 没清理，150ms 后仍会开口；② 在线语音尚未 `onstart` 时 `cancel()` 在 Chromium 上偶发不触发 `onerror`，8 秒后 `guard` 触发 `onFail`，**静音后照样冒出一句本机语音**！
   - **修法**：加模块级递增版本号 `speakGen` + 保存 `pendingTimer`、`activeGuard`，`stopSpeak()` 里递增 `speakGen` 并清除两个定时器；`go()` 和 `onFail()` 开头校验 `gen !== speakGen` 直接返回。
2. **关总开关不清理 `burstTimers` / `sayTimer`，且正在响的 5 声嘀嘀嘀打不断**（[useAlarmSound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmSound.js#L60-L98)、[sound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/utils/sound.js#L28-L52)）
   - 响第 1 声嘀时点静音或关开关，剩下 4 声会继续响完 1.3 秒；在 0.5 秒关开关、1 秒再开，旧的 `sayTimer` 和 12 秒 `burstTimers` 还会触发。
   - **修法**：`alarmTone()` 所有节点串过一个 `toneGain`（或存进数组），提供 `stopTone()` 立刻停音；`useAlarmSound` 增加 `watch(enabled, (on) => { if (!on) stopAll() })` 清掉全部定时器和声音。
3. **Chromium `SpeechSynthesisUtterance` 被 GC 回收导致回调静默失效**（[sound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/utils/sound.js#L134)）
   - 局部 `const u = new SpeechSynthesisUtterance(text)` 无外部引用，Edge/Chrome 播报期间常被垃圾回收，造成 `onstart`/`onend` 不触发，进而误触发 `guard` 中途掐断重念。
   - **修法**：模块级保存 `let activeUtterance = null`，`say()` 里赋值，`onend`/`onerror`/`stopSpeak()` 清空。
4. **`not-allowed` 被误判成在线语音故障**（[sound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/utils/sound.js#L144)）
   - 即使配了 `AutoplayAllowlist` 让 `AudioContext` 自动运行，Chromium 的 `speechSynthesis` 在未点击页面时仍可能抛 `not-allowed`。现代码把它当成网络失败，错罚在线语音 10 分钟并徒劳重调本机语音。
   - **修法**：`e.error === 'not-allowed'` 时不惩罚 `onlineRetryAt`、不切本机，而是将 `audioReady.value = false`（或在顶栏显式提示“点一下页面开启语音”）。
5. **语音列表异步加载慢时首句静默失败**（[sound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/utils/sound.js#L149-L152)）
   - `speak()` 开始时若 `voiceschanged` 还没来过，`onlineVoice` 和 `localVoice` 都是 `null`，直接静默返回 `false`。
   - **修法**：`speak()` 开头若 `!onlineVoice && !localVoice`，先现场调一次 `pickVoice()`。
6. **`initAudio()` 永久监听点击且无短路判断**（[sound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/utils/sound.js#L18-L19)）
   - 每次点击/按键都调 `c.resume().then(sync)` 建新 Promise。
   - **修法**：`unlock` 开头加 `if (c.state === 'running') return`。
7. **`useAlarmSound` 缺少 `{ immediate: true }` 与空数据保护，且依赖稳定的 `a.id`**（[useAlarmSound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmSound.js#L72-L86)）
   - 加上 `if (!d) return` 和 `{ immediate: true }` 与 [useAlarmMoment.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmMoment.js#L56-L57) 保持一致；第二阶段写 `/api/screen` 后端时，**必须保证同一条进行中报警的 `a.id` 在每次 10 秒轮询里完全不变**（如 `db + ':' + alarmId`），否则会每 10 秒重响且静音失效。

---

### 处理优先级总表

| 分类 | 事项 | 具体改法（一句话） |
| :--- | :--- | :--- |
| **部署前必须改** | 修复离线矿测点在线率穿帮 | [screen.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/mock/screen.js#L372) 将 `sensorsOnline` 改为 `offline ? 0 : sensorsOnline`，消除玉华离线时顶栏仍显示 99.7% 的矛盾。 |
| **部署前必须改** | 修复连响 12 秒截断语音 | [useAlarmSound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmSound.js#L17) 去掉写死的 `12000ms`，改为第 1 次语音 `onend` 后隔 3 秒响第 2 次（25 秒兜底）。 |
| **部署前必须改** | 修复静音/关开关仍出声和 GC 断音 | [sound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/utils/sound.js#L133-L172) 加 `speakGen`、清 `guard`/`150ms` 定时器、加 `stopTone()`、模块级持有 `activeUtterance`，[useAlarmSound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmSound.js#L72) 监听总开关关闭清空定时器。 |
| **部署前必须改** | 修在线语音兜底与权限错误 | [sound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/utils/sound.js#L144-L152) 超时从 8 秒缩到 3.5 秒、`not-allowed` 不罚在线语音、`speak()` 前补调 `pickVoice()`、`unlock` 已 running 时短路。 |
| **部署前必须改** | 调音色音量、间隔与入场防抢声 | [sound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/utils/sound.js#L33-L42) 音量 `0.55→0.30`、频率改 `[660,660,880,660,880]`；[useAlarmSound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmSound.js#L15) 重复间隔 `2→3 分钟`、语音延迟 `1500→1800ms`、等入场结束再首响。 |
| **部署前必须改** | 修正语音文本念法与危险度排序 | [useAlarmSound.js](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/composables/useAlarmSound.js#L22-L45) 按甲烷优先+超限倍数排序，去气体词/前缀/中文连字符、4 位编号转中文数字、矿名补“矿”字、加读数判空。 |
| **部署前必须改** | 顶栏静音按钮状态与风格统一 | [TopBar.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/TopBar.vue#L21-L22) `!audioReady` 时隐藏静音按钮、`.mute` 改半透红底+细边；[AlarmMoment.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/AlarmMoment.vue#L17) 修正静音 tooltip 文案并给 `.banner` 加 `max-width: 1040px`。 |
| **部署前必须改** | 传感器板块防挤碰、对齐与文案明确 | 标题改 `重点传感器在线`，[LayoutA.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/layouts/LayoutA.vue#L223) `.sband` 改 `left:432px; width:916px; bottom:44px`，[MapLegend.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/MapLegend.vue#L17) 改 `left:890px; bottom:16px`，[SensorBand.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/SensorBand.vue#L15-L79) 收窄内边距、0 总数显示 `—/未接入`、片区头补小计、首末弹框对齐边缘。 |
| **部署前必须改** | 巡视卡小曲线防撞车与空值/0 阈值修复 | [PatrolCard.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/components/a/PatrolCard.vue#L28-L117) 标题精简为 `近 24 小时XX最高`、加悬停圆点、CO 报警值补 `ppm`、全 0 不标峰值小时、`null` 显示 `无数据`、超限判定改 `alarm > 0`。 |
| **部署前必须改** | 演示与正式版声音开关隔离 | [App.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/App.vue#L96) 改用 `USE_MOCK ? 'aqjk-sound-demo' : 'aqjk-sound'`，避免演示期关声音影响正式上线。 |
| **以后再改** | 接真数据时补严传感器在线与 `1004` 口径 | 后端在线数必须排除断线/故障/分站不通状态，补齐 `局通`、地面主扇区分和排除词，剔除 `1004` 里的风筒/馈电，限定 `0044` 仅限托管库或名称含甲烷/瓦斯。 |
| **以后再改** | 补齐语音报警类型与恶化破静音 | 语音报警补上甲烷断电(`002`)、甲烷馈电异常(`003`)、主通风机停(`1010`)，静音表记录当时读数并在翻倍或破高危红线（甲烷≥1.5%/CO≥100ppm）时自动打破静音。 |
| **以后再改** | 多标签页防重音与后台切回同步 | 用 `BroadcastChannel('aqjk-sound')` 同步静音/开关并单页发声，[App.vue](file:///Users/jiangqianli/Documents/xjlw/code/aqjk/web/src/App.vue#L119) 加 `visibilitychange` 切回即刷新；给领导 Edge 配“永不休眠 + 自动播放白名单”。 |
| **以后再改** | 正式上线替换公网在线 TTS | 接真数据前用后端内网离线 TTS（如 `sherpa-onnx` 生成 WAV）或默认本机 `Huihui/Yaoyao`，避免煤矿真实报警明文外发微软服务器。 |
| **以后再改** | 补分站在线与下钻联动 | 第二阶段在 `SensorBand` 标题行右侧加 `分站 326/326`（悬停看各矿），第三阶段支持点击板块格子跳单矿页筛选离线测点；巡视卡曲线小时改由后端随数据返回。 |
| **不用改** | 静音时长维持 10 分钟、不做永久单条静音 | 10 分钟正好覆盖新安单次炮烟超限（10～15 分钟）且防漏处置，现有机制合理。 |
| **不用改** | 不把分站塞进 7 格、不给局扇停/烟雾出声 | 7 格宽度已到极限，局扇停（日均近百条）和烟雾（30 天百余条短时误报）出声会严重扰民。 |
| **不用改** | 传感器名称保持 `甲烷 / 主通风机` | 与全屏其他板块（名册、巡视卡）及 42 号标准一致，无需为口语“瓦斯/主扇”改名。 |
---

## Claude 的核对（12-09 19:50 只读查库）

- 属实：设备开停（1004）里赛尔六矿有 8 个馈电、森泰 3 个风筒；另外天山俄矿晚上多了 4 个"调试"测点。→ 演示数据纠正（设备开停 93、温度 509），以后后端规则排除。
- "局通"不在 1004 里（在 1001 局扇里），规则里加上无妨。
- 温度排除词要收窄：张双楼"电机温度"该排除；郭家河"地面瓦斯抽采泵房"的甲烷、玉华"抽放泵站…环境温度/激光甲烷"是测环境的，要算；百贯沟主通风机的"电机"测点就是主扇本身，要算。Gemini 给的排除词（抽采、抽放、电机）一刀切会误排。
- "断线测点照样每 20 秒更新时间"：12-09 晚三个库一个断线 / 故障测点都没有，验证不了，写后端时查。
- 12 秒连响截断、晓晓 8 秒兜底：Gemini 读代码时还是旧版，Claude 当晚已改成"念完 3 秒再响""热身"。

## 逐条对照（Claude 事先的自查在 `会话交接.md`）

- 一致、直接改：演示数据离线矿测点在线率（Claude 自查第 1 条）；1004 归类规则补全（自查第 2 条，Gemini 更全）；静音 / 关声音停不干净、句子被回收、not-allowed、现场挑语音、解锁短路；节奏（1.8 秒、入场后再响）；念法（排序、去气体词、矿名补"矿"、判空）；顶栏和横幅；板块（标题"重点"、"—"、"未接入"、"（离线）"、小计、弹框贴边、位置、图例）；小曲线；演示 / 正式开关分开。
- Claude 同意、时间不同：静音期间变严重就恢复响（Gemini 列"以后"，代码少，当晚做了）。
- Claude 微调：末尾的设备号（T1、11-T3、10-K）去掉不念（Gemini 说保留 T1/T2）——念出来是一串字母数字，领导听不懂。
- 不一致、问了用户：**提示音不改**（Gemini 要 0.30、高低音；用户刚听过说"声音对了"）；**晓晓 5 秒没开口才换本机语音**（Gemini 3.5 秒；没热身时第一次实测 3.1 秒）。
- 重复提醒 2 → 3 分钟：原来就是"按 Claude 和 Gemini 的推荐"，这次两边都认为 3 分钟合适，照改、告诉用户。
- 以后再改（写进计划）：在线口径排除断线 / 故障、外置归类规则、甲烷断电 / 馈电异常 / 主通风机停出声、多页面只一个出声、切回前台刷新、**真实数据不用微软在线语音**、板块加分站在线、报警 id 稳定；给 IT 的 Edge 策略清单。

# aqjk —— 安全监控联网展示（新版）

新疆联网展示系统重做版，只展示 11 个矿的安全监控数据。旧的 xjlw 暂时继续运行。

## 目录

- `web/` 前端：Vue3 + Vite + ECharts，按 1920×1080 设计，自动等比缩放
  - `src/config/mines.js` 11 个矿的编码、片区、地图位置（改位置就改这里）
  - `src/config/dict.js` 报警类型、状态颜色（来自接入标准附录 B；现行《煤安监办〔2019〕42号 附件2》和 v1.13 这部分一样）
  - `src/mock/screen.js` 演示数据；结构就是以后 `/api/screen` 的返回结构。按 `src/mock/realData.js`（2026-12-07 查库整理的各矿真实报警构成和测点）模拟
  - `src/layouts/LayoutA.vue` + `src/components/a/`：首页方案甲（全屏地图 + 两侧轻浮层，2026-12-07 选定）。`src/components/` 下只剩 `CountUp.vue`（数字滚动，方案甲也用）；12-07 的第一版旧布局（`?layout=old`）12-10 删了（3D 版 `?v=3d` 留着）
  - `src/components/a/baseMap.js`：地图底图自己在画布上画（地形晕渲、省份、厚度、发光边、有矿省份边界流光），`MapStage.vue` 里的 ECharts 只画点、线、标签，geo 是透明的、只当坐标系。经纬度→像素用 ECharts 的 `convertToPixel` 取两点算出（线性），两边严格对齐
  - `public/geo/`：`china.json` 省级地图，`relief-china.jpg` 地形晕渲（Natural Earth，公有领域），出处和裁剪范围见同目录 `README.md`
  - `src/api/index.js` 取数入口：`?mock=1` 用演示数据、`?mock=0` 用真接口；都没写时有后端就用真接口，本机只开 vite 时用演示数据（A6 改成运行时开关）
  - `src/config/fonts.js` 字体统一入口：标题用阿里妈妈数黑体（`var(--title)`），数字用 Barlow Condensed（`var(--num)`，ECharts 里用 `NUM_FONT`）。页面挂载前先等字体加载好（最多 3 秒），免得图表用回退字体画出来
  - `src/assets/fonts/alimama-shuheiti/` 数黑体官方 woff2 原文件和法律声明。**不要裁字、不要转格式**：法律声明不许"转换、拆分"。打包时法律声明会复制一份到 `dist/fonts/`
- `server/` 后端（2026-12-09 起，第二阶段 A）：Spring Boot 4.2 + Java 17 + Maven，打成一个 jar，页面（`web/dist`）也打进去由它提供，端口 18080。以后在 128.4 上用 WinSW 装成服务 `aqjk-api`
  - 打包：`bash server/build.sh`（先 `npm run check`，再用 `~/.local/opt/jdk-17` 跑测试、打包，产物 `server/target/aqjk.jar`）；`bash server/build.sh run` 打包后在本机起服务，打开 http://localhost:18080/ ，`/api/health` 看版本
  - 部署（12-10 A1b 起）：128.4 上是 Windows 服务 `aqjk-api`（目录 `D:\aqjk-api`：`aqjk.jar`、自带 `jre\`、WinSW `aqjk-api.exe/.xml`、`config\application.yml` 放三个库的连接、`data\` 本机 SQLite、`logs\`），地址 `http://10.208.128.4:18080/`。换版本：`bash deploy.sh`（部署前问用户），旧 jar 留成 `aqjk.jar.prev` 可回滚。Tomcat 的 `webapps\aqjk` 只放 `server/tomcat-redirect/index.html` 这一个跳转页。服务器上管账号：管理员命令行 `D:\aqjk-api\aqjk.cmd init-accounts | user … | audit …`
  - Maven 依赖走阿里云镜像：`pom.xml` 里用 id `central` 声明，只对本项目生效，不动 `~/.m2`
  - 配置：`src/main/resources/application.yml` 是默认值（11 个矿、现场特例规则 `aqjk.rules`，不含账号密码）。三个库的连接：128.4 上写在服务目录 `config/application.yml`（样子见 `server/config-example/`，不进仓库）；Mac 上用 dev 配置（`--spring.profiles.active=dev`，在 `server` 目录里运行）从项目根目录的交接 md 读。缺了哪个库、矿配错了库，启动时直接报错说清楚
  - 前端 `npm run dev` 时 `/api` 转给本机 18080
  - **登录（A1a，2026-12-10）**：Spring Security 7.2，设计照 `docs/布局评审-Gemini-第八轮.md` 末尾"用户的决定"，做法和数值见计划 A1a 下面 1～8 步。代码在 `server/src/main/java/com/xkjt/aqjk/auth/`（`SecurityConfig` 是总入口），本机 SQLite 在 `local/`（文件 `data/aqjk.db`，相对服务目录，不进仓库）
    - 不用登录的只有：登录页本身（`index.html`、`assets/` 下**一层**的入口 js、css、字体，`fonts/`、`geo/`）、`/api/health`、`/api/auth/me`、`/api/auth/password`。首页和演示数据在 `assets/app/`、语音包 `voice/`、其余 `/api/**` 都要登录，没登录回 401 + 原因码；这两个目录每次向服务器确认、只许浏览器自己缓存（`WebConfig`）。被挤下线、账号变了时按 F5，后端跳回 `/?reason=kicked|changed`，登录框照原因提示
    - 打包前 pom 会先清掉 `target/classes/static`（不清的话旧打包文件一直留在 jar 里，12-10 出过拆包前的入口带着演示数据还在公开目录的事），测试里也查"入口、首页那一包各只有一个"
    - 新写接口路径必须在 `/api/` 下，且标 `@RequireMineScope`（业务数据：参数里要有 `@AuthenticationPrincipal AqjkUser`，方法里用 `MineAccessGuard` 按账号的矿取数）/ `@SessionEndpoint` / `@AdminOnly` / `@AuditorOnly` / `@PublicEndpoint` 之一；`@PublicEndpoint` 和 `SecurityConfig.PUBLIC_API` 要一一对上、不许通配。不合格服务起不来（`ApiAnnotationCheck`）。10 秒一次的轮询接口要加进 `SessionGuardFilter.POLLING`（不算"在用"）
    - 账号用命令行管（服务开着也行）：`java -jar aqjk.jar init-accounts`（第一次部署建 sysadmin、sec_auditor、xkjt，密码只显示一次）、`user list`、`user create 账号 --role=VIEWER|OPERATOR --all|--region=xj|--mines=矿名`、`user scope|passwd|unlock|disable|enable|kick 账号`（`passwd` 默认重置成随机密码，只显示一次；`--set` 指定密码、照样查规则，ssh 远程加 `--stdin`；`--weak` 跳过规则，只许通用账号，用户 12-10 定 xkjt 用）、`audit [条数] [--event=LOGIN_FAIL] [--level=WARN|HIGH] [--user=账号]`；`help` 看全部。ssh 远程跑中文乱码加 `--utf8`
      - 找库：当前目录有 `config/application.yml` 就按当前目录，否则按 jar 所在目录；库文件不存在就不做（只有 `init-accounts` 会新建），用 `--db=文件` 指定别的。审计里操作人记成 `CLI_LOCAL:Windows用户名@主机名`
      - 锁定：同一账号同一台电脑连续错 5 次锁 15 分钟；个人账号 15 分钟内各处合计错 20 次整个账号锁，**通用账号不加这一层**（用户 12-10 定）；`user unlock` 连最近的输错记录一起清
    - 本机测试：`cd server && java -jar target/aqjk.jar --spring.profiles.active=dev`（测空闲超时可加 `--aqjk.auth.idle-timeout=3m`）。本机账号在 `server/data/aqjk.db`，在 `server` 目录里跑命令行要加 `--db=data/aqjk.db`（那里没有 `config/`，不加会去 `target/` 下找）
- `tools/Q.java` 只读查库小工具（Oracle 11.2，Python 驱动连不上，用 JDBC）：
  `java -cp ~/.m2/repository/com/oracle/database/jdbc/ojdbc8/19.33.0.0/ojdbc8-19.33.0.0.jar tools/Q.java <xj|sg|tg> "select ..."`（19.3 的旧路径 `~/.m2/repository/com/oracle/ojdbc/ojdbc8/19.3.0.0/` 也能用）
  账号从项目根目录的交接 md 里读，连接设为只读。
- `tools/Reconcile.java` A7 对账（12-11）：首页接口和独立写的核对 SQL 逐项比，口径只照 `docs/首页接口字段.md`、计划"数据口径"写，不引用后端 `screen` 包。`NO_PROXY='*' no_proxy='*' java -cp <同上的 ojdbc8>:<sqlite-jdbc 的 jar> tools/Reconcile.java 账号 [http://地址:18080] --local=server/data/aqjk.db [--detail] [--gap=180] [--exclude-gas] < 密码文件`（`--local` 是后端的本机库，平台判的报警只在那里；`--counts 2026-12-04 2026-12-11` 不看接口、只数这几天各矿的报警 / 故障）（密码从标准输入读一行；`--detail` 把对上的也打出来）。夹心法：取接口 → 用接口的 `updateTime`、各库 `dataTime` 当"现在"跑 SQL → 再取接口。A 档必须一样：接口自身闭环、各矿今日报警 / 故障、近 24 小时 CO 超限、较昨日、24 个整点的报警 / 故障 / 标校和前一天同时、有效测点数和 7 类总数、最近结束前 10 行；B 档落在前后两次接口之间算对：在线测点（含 7 类）、进行中报警 / 故障、此刻甲烷 / CO 最高值。最后一行"A 档 x 项、B 档 y 项不一致"，退出码 0 全对。本机跑：起本机 jar（dev 配置），用本机测试账号（`user enable` + `user passwd --set --stdin`，再走一次 `/api/auth/password` 改掉临时密码）。C 档曲线抽查还没做（上线后）
- `tools/a7.sh` 上线后连着 3 天对账：在终端里 `bash tools/a7.sh`，输一次对账账号 `a7check` 的密码（自己定的），按北京时间 00:08 / 10:00 / 16:00 / 22:30 自动跑 `Reconcile`，结果写 `docs/对账/`，12 次跑完自动停用账号；`--once` 只跑一次。线上本机库每次拷一份、用完就删
- `tools/Plan.java` 看执行计划（A2 起每条上线的 SQL 都先看三个库）：`java -cp <同上的 ojdbc8> tools/Plan.java <xj|sg|tg> "select ... from XJLW.SENSOR_MONITOR_20261209 where sensor_code = :b1 and updatetime >= :b2"`（表名带主人：xj 是 XJLW、sg 是 XKJT、tg 是 MKTG；`all` 只适合不带主人的 SQL）。只 EXPLAIN、不执行；大分表全表扫、估计百万行以上的整表 / 整索引扫描会标出来（退出码 2）。用新平台的只读账号登录
- **三个库的账号**：新平台（后端、本机 dev、连真库测试、`Plan.java`）用只读账号 `AQJK_READ`（12-10 建，`CREATE SESSION` + `SELECT ANY TABLE`，密码在交接 md"…（aqjk 只读）"三行），表的主人在 `application.yml` 的 `aqjk.dbs.xx.schema`；`Q.java` 还用解析程序的账号（要查 `dba_*`、`v$`）
- 后端取数层（A2）：`server/src/main/java/com/xkjt/aqjk/oracle/`。`OracleDbs.get("xj")` 拿到一个库，`read(QueryKind, 名字, s -> s.list(sql, 行转换, 参数...))` 查（只读事务、限时、出错统一成 `DbException`），定时采集用 `scheduleCollect`，页面点出来的查询用 `online`；SQL 里的表名只从 `tables()`（白名单）拿，时间参数用 `DbTime.fmt`。连三个真库的测试平时不跑：`cd server && mvn -q test -Dtest=OracleLiveTest -Daqjk.live=true`（默认用解析程序的账号；用只读账号加 `"-Daqjk.live.xj=新疆联网（新疆库，aqjk 只读）"` 等三个参数，行名见交接 md）
- 采集和内存缓存（A3，12-10 第十一轮评审后改过）：`server/src/main/java/com/xkjt/aqjk/screen/`。`ScreenCache` 给三个库各建一个 `DbCollector`，跑在 A2 的采集线程上：每 10 秒一轮实时（库时钟、`MINE_INFO`、`SENSOR_INFO`，加报警按 `UPDATETIME` 增量——同一个只读事务，增量单独限时、失败不连累实时，落后 2 小时改全量），每 5 分钟 5 分钟统计（启动时 1 小时一段补 24 小时，失败从断点接着补），每 30 分钟报警全量对账；每库一份不可变快照 `DbSnapshot`（`AtomicReference`），实时、报警、统计、对账各有一个 `Part`（载入过没有、最后成功、最后失败、错误种类、连续失败次数）。
  - 快照要点（A4 / A5 用，细节看代码注释和计划 A3"做了什么"）：`DbSnapshot.now` 是最后一次实时成功时库的时钟（库断了就停住，不会把矿改写成离线）；`MineFacts` 里一类数据没载入过就是 `null`（报警没载入时 `events` / `ongoing` / `gasBeforeOffline` 是 `null`，不是空列表，别当成 0 报警），实时没载入时 `realtimeLoaded=false`、不算离线；离线按 `lastSeen`（按库的时钟最后一次看到矿在动，页面"最后上传 X 前"用它），`lastUpload` 是矿的时钟、只排查用；进行中报警 `LiveAlarm` 同一事件合成一条（主报警优先超限、其余在 `companions`），开关量文字在 `text`（`ON_DES` / `OFF_DES`）；3.9 起进行中含平台判的（`event.source()`），矿上报的甲烷 / CO 报着警断线照挂（靠上一份快照的 `prevLive`），`readingLost`（读数不可信、页面给峰值）、`recoveredSince`（读数回到报警值以下满 15 分钟的起点；满 24 小时不再算进行中），规则在 `SnapshotBuilder.liveOf`；平台判定看的矿上报警先过 `SnapshotBuilder.closeOrphans`（孤儿当它在开始那一刻结束）；矿上的馈电异常 003 顶不了平台判的读数超限（`AlarmEvent.standsFor`，用户 12-12 定）；离线矿的 `ongoing` 是空的，离线前没恢复的甲烷 / CO 报警在 `gasBeforeOffline`；报着甲烷 / CO 测点被删了的在 `gasRemoved`（30 分钟）；列表合成一行行在 `Incidents`（3.10，和今日报警同一个口径）；曲线 24 个点，没数据的小时是 `null`，最后一个点（当前小时）补了此刻最高值和确实在超限的峰值口径在 `SnapshotBuilder`（在线、最高值、进行中、离线、曲线）、`AlarmTally`（今日报警、较昨日、逐小时、CO 超限次数；短时间反复报的按 `aqjk.tally.*` 合成一次，规则在 `AlarmTally.Merge`）、`SensorRules`（7 类，规则在 `application.yml` 的 `aqjk.rules`），取数 SQL 在 `OracleSource`（每条都在三个库看过执行计划，带索引提示）。快照里是全部矿的数，`ScreenCache.snapshots()` 只在本包可见（A4 必须先按账号的矿挑）。设置 `aqjk.collect.*`（默认值见 `CollectProperties`）。连三个真库跑一遍、打印每个矿的数：`cd server && mvn -q test -Dtest=ScreenLiveTest -Daqjk.live=true`（用只读账号）；停机补算拿真库回放一段（只在内存里判，打每段耗时和判出了什么；`-Daqjk.replay.scale=0.3` 把报警值调低做对照）：`-Dtest=ScreenLiveTest#replayGap -Daqjk.live=true -Daqjk.replay.from="2026-12-11 08:00:00" -Daqjk.replay.to="2026-12-11 12:00:00"`；某一天反复报警按不同间隔合并后各是几次：`-Dtest=ScreenLiveTest#replayMergeOneDay -Daqjk.live=true -Daqjk.replay.day=2026-12-10 -Daqjk.replay.until=23:59:59`
- `tools/pair_names.py` + `tools/pair_names_xlsx.py` 成对传感器名称核对清单（12-11，给领导转各矿改名用）：三个库各跑一遍 `select mine_code, sensor_type, sensor_code, sensor_address, sensor_value_other from sensor_info where is_valid='Y' and is_new='Y' and mine_code in (该库的矿) and (sensor_type in ('1001','1002','1010') or (sensor_type='1004' and 地址带局扇 / 主扇 / 备扇 / 主风机 / 备风机 / 局部通风、不带压风机))`（Q.java 去掉 `setMaxRows` 和打印 SQL 那行另存一份，三份去掉表头拼成一个 TSV）→ `python3 -I tools/pair_names.py 名单.tsv 结果.json` → `python -I tools/pair_names_xlsx.py 结果.json 输出.xlsx "数据时间" ["更正说明"]`（12-11 起只出局扇、主扇，风门不核对）（要 openpyxl：系统 Python 不让装，在草稿目录建 venv、走阿里镜像装）。规则：局扇一个带"主"一个带"备"、主扇同一风井"1号 / 2号"、风门"××风门1 / ××风门2"。**12-11 改（用户纠正）：主备不只认字面"主 / 备"**——"工作 / 备用""主 / 副"都是主备，同一地点有带备的、没明写主的，不带的就是主；主扇"主 / 备"和"1号 / 2号"都认（12-11 发出去的清单是改之前跑的，多列了局扇 22、主扇 10 个，见计划同停同开第 2e 步）；**风门不配对**（矿上说一个风门一个测点，见计划同停同开第 2d 步）
- `tools/stat_issues_xlsx.py` 各矿 5 分钟统计数据问题清单（12-11，给领导转各矿找厂家改）：数和例子写在脚本里（查法见计划"实时值判出的报警也算"3.1），`python -I tools/stat_issues_xlsx.py 输出.xlsx`（要 openpyxl，同上）
- `docs/协议/`：数据接入协议原文（12-11 用户给的）。`煤安监办〔2019〕42号 附件2.pdf` 是现行标准，传感器类型（B.2）、报警类型（B.3）、测点状态位（B.4）都照它；`煤矿三大系统感知数据接入细则（试行）的补充.doc` 和首页有关的只有"开 / 停描述按国家字典、0 / 1 意义不许改"（开关量文字据此按 B.2 给）
- 首页接口（A4，12-11）：`GET /api/screen`（`web/ScreenController`，`@RequireMineScope`）→ `screen/ScreenProjector.project(AuthorizedMines)`：按账号能看的矿从快照现算（快照不出 `screen` 包），结构照 `web/src/mock/screen.js`，**逐字段说明在 `docs/首页接口字段.md`**（没取到是 `null`、三个库用同一个"现在"、新加的 `gas` / `companions` / `db` / `health` / 矿状态 `unknown`，第十二轮加的 `serverTime` / `startedAt` / `gasBeforeOffline`、A5 判定规则、A5 / A6 前端要跟着改的）。结果按（各库快照版本, 矿集合）缓存，只往新版本换；`serverTime` 每次请求现贴、不进缓存。片区名在 `application.yml` 的 `aqjk.regions`；传感器类型名、单位、开关量报警文字在 `screen/SensorTypes`（照标准 B.2，不用库里的 `SYS_DICT`）。本机连真库看返回：`java -jar target/aqjk.jar --spring.profiles.active=dev` 起服务，用本机账号登录后 curl（本机库里有两个停用的测试账号 `a4all`（全部矿）、`a4zsl`（只看张双楼），要用就 `user enable` + `user passwd --set`，第一次登录要先走 `/api/auth/password` 改密）
- `tools/voice/` 离线语音包（2026-12-09）：报警播报用的录音片段，Qwen3-TTS 在 HP战99 上预先生成，页面报警时按顺序拼起来放（`web/src/utils/sound.js`），不连外网。成品在 `web/public/voice/v1/`（文件名是那句字的哈希，`web/src/utils/voiceText.js` 的 `clipId`）
  - 念什么：`web/src/utils/voiceText.js`（页面和脚本共用，改了念法要重新生成）
  - 测点：`sensors.tsv`，三个库只读查有效的甲烷、CO 测点（每个库只查 `mines.js` 里 `db` 是它的矿）：
    `select mine_code, sensor_type, sensor_code, sensor_address from sensor_info where is_valid='Y' and is_new='Y' and sensor_type in ('0001','0011','0043','0004') and mine_code in (...)`（托管库再加 `'0044'`；Q.java 最多 400 行，要去掉 `setMaxRows` 那行另存一份再查）
  - `node tools/voice/build-list.mjs` → `list.tsv`（id、类别、页面拼的字、交给语音合成念的字）
  - HP战99 上（WSL 系统 `vllm`，环境 `/opt/qwen3-tts`，工作目录 `D:\qwen3-tts`，装法见 HP战99 的 `说明.md`）：`gen.py` 念成 wav → `check.py` 用 Qwen3-ASR 听一遍核对 → `post.py` 去静音、拉齐音量、转 Ogg Opus 24kbps，拷回 `web/public/voice/v1/`
  - 新测点：页面先念每矿通用的"X 矿，一处 CO 测点超限"，把新测点加进 `sensors.tsv` 重新跑一遍（已有的 wav 会跳过）

## 版本管理

本目录是 Git 仓库（2026-12-07 建，本地，没有远程）。`node_modules`、`dist`、`release/` 下的打包产物和安装程序不进仓库（见 `.gitignore`）。账号密码不放进本仓库：`tools/Q.java` 运行时从项目根目录的交接 md 里读。

## 本地运行

```
cd web
npm ci --registry=https://registry.npmmirror.com  # 建议 Node 24，按锁文件安装（含开发依赖）
npm run check      # ESLint → Vitest → 生产构建；server/build.sh 也走这一步
                   # 可单独 npm run lint、npm test；测试读取仓库内 application.yml，不连数据库、不实际播放声音
npm run dev        # 打开 http://localhost:5180
                   # 默认是方案甲（2026-12-07 选定）；?v=3d 是 3D 版（已封版）
                   # 截图用：再加 &still=1（数字不滚动、不自动巡视、边界流光停在固定位置）、&focus=新安（巡视卡先看哪个矿）、
                   #   &tip=新安（地图悬停提示一直弹着这个矿）、&popover=all（一打开就钉住全集团报警浮框）/ &popover=郭家河（钉住这个矿的，开在巡视卡旁）
                   # 演示数据还是真接口（A6）：?mock=1 演示数据、?mock=0 真接口；都没写时后端开着用真接口，只开 vite 用演示数据
                   # 单矿概览：双击名册行或地图矿名，或点巡视卡「单矿概览」；Esc 返回。演示直达 ?mock=1&lite=1&overview=1&focus=新安
                   # 看平台判的、反复报的、断线、删点这些少见情况（3.10，只在演示数据里）：&cases=rt,handover,stat,repeat,again,lost,back,removed（清单在 web/src/mock/screen.js）
                   # 看数据滞后 / 中断（A5，只在演示数据里）：&health=xj:down,sg:stale:180,tg:alarms（down 没载入过、loading 刚开机、
                   #   stale:秒 停在几秒前、alarms 只有报警没载入、alarms:秒 报警停住、stats 曲线没载入；判定规则见 docs/首页接口字段.md）；
                   #   &linkdown=5 开页 5 秒后假装和后端断了（连续失败 2 次、离第一次失败 8 秒以上才出靛紫细条，"最后上传""已持续"停住）。矿名在参数里不认时用矿编码（&states=620823009201:offline）
                   # 笔记本调试嫌烫：加 ?lite=1 低功耗模式（3D 1 倍像素、无辉光、30 帧；2D 地图不扩散不走光点），大屏上别加
                   # 登录：本机后端（18080）开着时，页面先问 /api/auth/me，没登录就是登录页、一律真提交；
                   #   后端没开时照旧直接进首页（演示数据），加 ?login 看登录页样子：随便输就进首页；?login=err 输错（之后每次都算错，再错 4 次锁定）、
                   #   ?login=lock 已锁定（按钮倒计时，换个账号就能点）、?login=caps 大写锁定、?login=pwd 密码到期改密码那一屏、&reason=expired / kicked 被退回登录页的提示
npm run build      # 产物在 web/dist（入口是登录页，首页和演示数据分在 assets/app/，打包时检查入口里不许混进演示数据）；由后端 jar 提供
```

### A9 观测

从仓库根目录运行 `node tools/home-soak.mjs /tmp/aqjk-home.jsonl 86400 chrome`。使用 Node、已安装的 `web/node_modules`、Git、tar、Playwright 和本机 Chrome（或把最后一个参数换成 `msedge`）。Playwright 若单独安装，可用 `NODE_PATH` 指向它所在的 node_modules。输出文件必须是新路径。脚本从当前提交抽取独立前端副本，用本机回环地址运行演示首页，禁用热更新，每分钟记录 JS 堆、DOM 节点、监听器、页面错误和数据时刻。结束时核对版本、实际跨度、采样间断、时刻是否前进及分时内存低点，不能只看末次值。没有 `end` 或有长间断需查原因。此脚本只验演示首页，不覆盖生产服务及下钻页。

后端开启 Oracle 时启动约 1 分钟后，随后每 5 分钟写 `A9 JVM` 和 `A9 SQL` 日志。`startMs` 用于区分进程重启，`uptimeMs` 为进程运行时长。SQL 按库及业务名汇总单条执行、读取和映射耗时（微秒），包含失败查询，另计错误次数，不含连接池等待。原有慢查询日志仍覆盖整个只读事务。日志无 SQL 本文和查询参数。持续验收要覆盖完整 24 小时，区分本地联库和线上环境。

整套页面观测用 `node tools/home-soak.mjs /tmp/aqjk-drill.jsonl 86400 chrome drill`。在单矿、测点、历史、首页、报警明细、统计、高频曲线和返回统计之间循环，每分钟操作一次，按 `screen` 比较同一页面分时低点。小于三分钟的试跑会加速切页，`unchanged` 包含正常的刷新间隔，不作长测验收。

`python3 -B tools/soak_report.py browser 文件.jsonl` 或 `python3 -B tools/soak_report.py backend 后端日志` 只读汇总单次运行。`covered24h` 表示采样覆盖时间满足检查条件。浏览器需要结束记录和实际运行满时，按页面对照 `hourlyLow`，仅使用序号小于 `fullHours` 的完整小时。后台按进程启动标识查重启，要求每批有三库查询，平均耗时用调用次数加权，原始批次均值已向下取整至微秒。工具暂以浏览器间隔超过 90 秒、后台超过 360 秒作为需排查的空档。验收另查 `errors`、`unchanged`、内存和 DOM 趋势、慢查询及补算日志。轮转日志按同一进程从旧到新依次传入，例如 `python3 -B tools/soak_report.py backend aqjk.log.2026-12-12.0.gz aqjk.log`。同一天有多个分卷时按数字顺序逐个列出。工具逐行读取，不解压到磁盘。若已跨日，请先核对分卷是否齐全。

浏览器报告按页面分别给出 `heapMiB`（JS 已用堆）、`heapCapacityMiB`（堆容量）、`embedderHeapMiB` 和 `backingStorageMiB`。后两项沿用浏览器原始计数，不能用来推断整个浏览器的常驻内存。某项数据不全时该页该项为 null。后端 `committedMiB` 为 JVM 已提交的堆容量。各项独立看走势，勿相加。

后端 `errors` 兼容原报告，等于 `sqlErrors`，只统计执行过的 SQL。另看 `collectorErrors`（实时、增量、全量、统计和启动补曲线失败）和 `hasErrors`。`slowTransactions` 含连接等待，可能与失败重叠，不要把三项相加。`sqlFailureBatches` 按库和查询列出出错的汇总批次与之后首个无错误批次 `nextCleanBatch`，后者为空表示没有后续同项成功样本。各批次的平均值和最大值覆盖整批查询，无法拆出单次失败的耗时。`collectorFailures` 只记库、阶段、次数和时间。`laterSuccessBatch` 跳过覆盖失败时段的首个汇总，列出随后相应查询无错误的批次时间，无法精确定位恢复秒数。`completedReplays` 按库和截止时刻配对停机日表、统计补算完成记录，`statsAt` 为空需继续核实。日志时间带时区，回放区间按北京时间。`covered24h` 只验时长和连续性，满时仍需复核异常。

`processingIssues` 将单矿补算登记、排队、重试、超窗、停机补算和判定等异常按库和阶段列出。`completedMineReplays` 只记库、回放区间、读取行数和完成时间。没有矿号，不能据此将同库的重试和完成自动配成一对。`errorLogLines` 单列 ERROR 日志行数，与已有分项可能重叠。`hasErrors` 也包含上述处理异常与 ERROR 日志。查单矿任务是否还在队列里时，另核对对应实例的 `mine_recovery` 表。

## A7 轮次复核

在项目根目录运行 `python3 -B tools/a7_report.py docs/对账 --first '2026-12-12 22:30'`。`--first` 填本轮第一个正式计划时刻（北京时间）。只读结果和进度，不登录、不运行对账、不写原目录。

- `registered` 按进度登记，`zero` 要求末次 A、B 都为零，三库时刻、各核对章节及退出码齐全且没有 `!!` 警告。`firstDifferences` 保留重试前的差异数。脚本只看报告格式和摘要，发现差异仍须看原始差集。
- `exactSchedule` 只说明开始分钟是否依次命中 12 个时刻。`missingSlots` 包括还没到的时刻。`offSchedule` 可能是唤醒后补跑，按实际时段单独核实。`unregistered` 可能是试跑、失败或正在写的文件，不计正式轮次。
- 进度记结束分钟，文件名记开始分钟。上一登记后取最近一份，时差超过 5 分钟标 `checkTiming` 请人工核实对应关系。5 分钟是工具提示，未改对账脚本或业务规则。另看 C 档抽查、实际覆盖日期和矿方核实结果。

## A7 C 档曲线抽查

`tools/CurveCheck.java` 复用 `Reconcile.java` 的只读连接和分类，另查统计月表，按测点和标注起点去重，排除与断线、标校重叠的时段。无效开始时间忽略，已填结束但无法解析时按开始时刻收尾。重传时优先取有效且更晚的结束。核对 23 个完整小时。当前小时还有实时与报警补值，只查是否低于统计下界。最新一小时若有新统计到达，或未结束的断线刚恢复，需回看原始记录辨明差异。快照与库查询时间应尽量接近。

在已配置只读连接的开发机可按下列方式取样。样本保存在仓库外，仅含数据时刻、所选矿编码和两条曲线。每库用一个归属该库的配置矿编码，不传该库参数就跳过对应样本。也可传入已经授权取得的首页 JSON，只保留 1 至 3 座待查矿，保留原 `updateTime`。使用与 A7 相同的 JDK 17 和 ojdbc8，设 `OJDBC` 为 jar 路径。

```sh
umask 077
out=$(mktemp -d)
(cd server && mvn -q -B test -Dtest=PointHistoryLiveTest -Daqjk.history.live=true -Daqjk.curve.live=true \
  -Daqjk.curve.out="$out" -Daqjk.curve.xj=652923021507 -Daqjk.curve.sg=620823009201 -Daqjk.curve.tg=141026014453)
javac -encoding UTF-8 -d "$out" tools/Reconcile.java tools/CurveCheck.java tools/CurveCheckTest.java
java -cp "$out" CurveCheckTest  # 合成用例，第二组刻意制造 3 处差异，不连库
java -cp "$out:$OJDBC" CurveCheck "$out"/*.json
```

## 白天矿报时差抽样

在已配置只读连接的开发机，用项目的 JDK 17 和 ojdbc8，在北京时间白天执行。输出用仓库外的新文件。测试类只用合成样本。

```sh
umask 077
out=$(mktemp -d)
javac -encoding UTF-8 -d "$out" tools/Reconcile.java tools/YcbjLatency.java tools/YcbjLatencyTest.java
java -cp "$out" YcbjLatencyTest
java -cp "$out:$OJDBC" YcbjLatency 60 "$out/day.tsv"
```

每 15 秒查询三个库近 30 分钟更新的矿报。第一轮只建立基线。按矿、测点、类型和开始时间区分事件，开始和结束分别计一次，首见已结束的事件两项都记。`poll` 行末列是该轮异常时间行数，`start`、`end` 行末列是首次查到时库时钟减矿方填写时刻的秒数，包含轮询误差和时钟差。负值照录。先核每个库的首末时刻和轮询间隔，再分库、分阶段看样本量、分位数和超过宽限的次数。中断、样本不足和矿方事后补传应单独核实。输出不含测点、地点、原因和处置。

取样结束后运行 `python3 -B tools/ycbj_report.py "$out/day.tsv"`。按库核对 `elapsedMs`、`dbSpanSeconds`、`maxGapMs`、`maxDbGapSeconds` 和库时钟未前进次数。异常时间行数按轮累加，同一问题行可能重复出现。分位数使用含负数的升序第 ⌈0.95 × n⌉ 项，样本为空时返回 null。`over90` 和 `over120` 只统计严格超出的次数。`previousPollOver90` 和 `previousPollOver120` 用上轮同库时刻减矿报时刻，表示上次查询仍未看到且当时已超过对应秒数。库时钟未前进的这轮观察单列为 `unbounded`。两种时差均含矿钟和库钟偏差，只能说明在该查询范围内何时可见。缺一库或缺少轮末标记会拒绝汇总，完整的短测仍会出数，需另核实持续时长和是否处在白天。

### Edge 全流程轮换

`node tools/home-soak.mjs 新文件.jsonl 86400 msedge full` 在独立演示副本里做 19 步轮换。统计页展开简报，从高频测点曲线返回后收起，两次都核对图表高度。以 `drill` 为基础增加异常复核、局扇矿报曲线、突变试算、统计尖峰、试算曲线和每日简报。用 70 秒做两轮快速预检，查看 `python3 -B tools/soak_report.py browser 新文件.jsonl` 的页面和顺序。长测使用实际时间，快速预检不能替代长测。工具启用浏览器沙箱，Mac 上的 Edge 159 在本机需要该设置才能正常绘制画布。Windows 的临时开发副本使用目录联接。

### 单矿断传恢复

单矿离线时同库其他矿照常采集。发现上传或测点时刻重新前移后，SQLite V8 `mine_recovery` 保存该库、该矿的缺口。等库时钟前进 5 分钟，全量更新矿报，再按 5 分钟一段读该矿日表，预热 35 分钟，最多回看 48 小时。恢复后的 5 分钟只用于日表事件收尾。统计从缺口前 60 分钟起分小时补，曲线允许先刷新，待回放区间的尖峰判定等日表。同矿两次恢复的统计回看时段有重叠时，后一个任务把重叠段留给前一个任务，独有部分照常判定。停机补算的统计也避开待回放的单矿时段。任务失败后保留重试，重启可重放。超过矿报留存窗口的任务保留并记错误，需人工核查。等待 5 分钟无法保证三类文件都已入库。

`cd server` 后运行 `mvn -q -B test -Dtest=MineRecoveryTest` 做模拟。开发机只读样本用 `mvn -q -B test -Dtest=MineRecoveryLiveTest -Daqjk.recovery.live=true`，使用独立临时 SQLite。玉华 2026-12-12 10:46 至 11:36 为模拟恢复边界。12-13 11:04:55 至 12:12:59 和 12:19:47 至 13:24:23 取自开发实例的实际恢复记录，按起报时间核对矿报明细和三分钟计数，见 `docs/异常分布.md`。实测窗口固定日表、统计、矿报及合并前后计数，后续有迟到或订正需复查差异。矿报文件时间会随补传而变，首次核实的晚更新条数只作下界。重跑受报警留存窗口和日表可见性限制。回放不能证明解析端提交顺序。

现场提供解析日志后，可用 `python3 -B tools/recovery_report.py 矿编码 起始时刻 截止时刻 首次恢复时刻 日志文件...` 汇总。三个时间用北京时间 `2026-12-12T10:46:00` 的格式。起止区间按文件名时间左闭右开，恢复时间用大屏实际观察到的恢复时刻。合并对应时段连续且互不重复的 INFO 级日志，需要时指定 `--encoding gb18030`。原始日志留在仓库外。工具列出三类文件第一次和最后一次抓取、重复抓取、恢复满 5 分钟后仍抓取的次数、可关联文件的错误行和缺项。`lastFirstGrab` 是按文件名去重后最后一份文件首次出现的时刻，`lastFirstGrabOffsetSeconds` 是该时刻减首次恢复的秒数。`firstSeenAtOrAfterFiveMinutes` 只算恢复满 5 分钟后才首次出现的文件，`grabsAtOrAfterFiveMinutes` 还包含重复抓取。日志不全会将重试误作首次。默认日志仅在调用处理前记抓取，DEBUG 完成标记也不能证明事务提交。实际写完时刻需对照数据库连续观测或解析侧提交记录。

### 每日简报与内网模型验收

默认用程序模板。北京时间每天 07:30 开始汇总前一天的记录，按账号授权范围阅读最近 30 天简报。只有资料齐全且配置了模型，才会把已核算的汇总、气体明细、复核线索和候选句交给模型。只有授权范围和已发布范围一致时才显示该份模型正文，其余范围按有权查看的矿重新生成模板。

现场先向服务方确认模型名、完整接口、访问方式、从 128.4 发起请求的许可、上下文和并发限制，以及现有校对任务的可用时段。核准后可在独立目录用 JDK 17 运行 `java -jar aqjk.jar brief-check --synthetic`。只在该终端设置 `AQJK_CHECK_ENDPOINT` 和 `AQJK_CHECK_MODEL`。接口须为内网或回环 IPv4 的完整 chat/completions 路径，当前适配器不传认证信息。此命令不启动 Web 服务或采集，不读业务库，不发布。它只发送一次 11 座虚构矿的合成样本，包含五条气体和五条异常记录，不重写，不做并发测试。

退出码 0 表示收到符合正文规则的结果，1 表示请求或正文校验失败，2 表示配置不完整或无效。记录 `valid`、`elapsedMs`、`menuBytes`、`promptTokens`、`completionTokens`，模型未返回用量时对应值为 `null`。合成检查不能替代实际业务授权、限流约定和现场简报验收。

获得实际业务数据使用许可后再考虑配置 `aqjk.brief.endpoint` 和 `aqjk.brief.model`。正文校验失败最多改写两次，服务不可用时每隔 15 分钟重试，最多三次，仍不可用则发模板。完整用户消息超过 12,000 字节时也使用模板。启用前应另核对实际分词、气体明细、发布范围、异常回退和简报标注。

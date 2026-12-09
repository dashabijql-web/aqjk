# aqjk —— 安全监控联网展示（新版）

新疆联网展示系统重做版，只展示 12 个矿的安全监控数据。旧的 xjlw 暂时继续运行。

## 目录

- `web/` 前端：Vue3 + Vite + ECharts，按 1920×1080 设计，自动等比缩放
  - `src/config/mines.js` 12 个矿的编码、片区、地图位置（改位置就改这里）
  - `src/config/dict.js` 报警类型、状态颜色（来自接入标准附录 B；现行《煤安监办〔2019〕42号 附件2》和 v1.13 这部分一样）
  - `src/mock/screen.js` 演示数据；结构就是以后 `/api/screen` 的返回结构。按 `src/mock/realData.js`（2026-12-07 查库整理的各矿真实报警构成和测点）模拟
  - `src/layouts/LayoutA.vue` + `src/components/a/`：首页方案甲（全屏地图 + 两侧轻浮层，2026-12-07 选定）。`src/components/` 下其余组件是旧布局，`?layout=old` 打开，甲上线确认后删
  - `src/components/a/baseMap.js`：地图底图自己在画布上画（地形晕渲、省份、厚度、发光边、有矿省份边界流光），`MapStage.vue` 里的 ECharts 只画点、线、标签，geo 是透明的、只当坐标系。经纬度→像素用 ECharts 的 `convertToPixel` 取两点算出（线性），两边严格对齐
  - `public/geo/`：`china.json` 省级地图，`relief-china.jpg` 地形晕渲（Natural Earth，公有领域），出处和裁剪范围见同目录 `README.md`
  - `src/api/index.js` 取数入口，`VITE_USE_MOCK=false` 时改走后端
  - `src/config/fonts.js` 字体统一入口：标题用阿里妈妈数黑体（`var(--title)`），数字用 Barlow Condensed（`var(--num)`，ECharts 里用 `NUM_FONT`）。页面挂载前先等字体加载好（最多 3 秒），免得图表用回退字体画出来
  - `src/assets/fonts/alimama-shuheiti/` 数黑体官方 woff2 原文件和法律声明。**不要裁字、不要转格式**：法律声明不许"转换、拆分"。打包时法律声明会复制一份到 `dist/fonts/`
- `tools/Q.java` 只读查库小工具（Oracle 11.2，Python 驱动连不上，用 JDBC）：
  `java -cp ~/.m2/repository/com/oracle/ojdbc/ojdbc8/19.3.0.0/ojdbc8-19.3.0.0.jar tools/Q.java <xj|sg|tg> "select ..."`
  账号从项目根目录的交接 md 里读，连接设为只读。

## 版本管理

本目录是 Git 仓库（2026-12-07 建，本地，没有远程）。`node_modules`、`dist`、`release/` 下的打包产物和安装程序不进仓库（见 `.gitignore`）。账号密码不放进本仓库：`tools/Q.java` 运行时从项目根目录的交接 md 里读。

## 本地运行

```
cd web
npm install --registry=https://registry.npmmirror.com
npm run dev        # 打开 http://localhost:5180
                   # 默认是方案甲（2026-12-07 选定）；旧布局加 ?layout=old（甲上线确认后删）
                   # 截图用：再加 &still=1（数字不滚动、不自动巡视、边界流光停在固定位置）、&focus=新安（巡视卡先看哪个矿）、
                   #   &tip=新安（地图悬停提示一直弹着这个矿）
                   # 笔记本调试嫌烫：加 ?lite=1 低功耗模式（3D 1 倍像素、无辉光、30 帧；2D 地图不扩散不走光点），大屏上别加
npm run build      # 产物在 web/dist，可直接放到 Tomcat/Nginx 下
```

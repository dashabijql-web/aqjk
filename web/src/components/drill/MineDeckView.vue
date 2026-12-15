<template>
  <div class="mine-view">
    <!-- 顶部 11 矿战术速切条 + 视图模式切换 -->
    <div class="mine-strip">
      <div class="strip-list deck-scroll">
        <button
          v-for="m in authorizedMines"
          :key="m.code"
          type="button"
          class="m-chip"
          :class="[m.status, { active: m.code === mineCode }]"
          @click="$emit('switch-mine', m.code, m.name)"
        >
          <i class="led" />
          <span class="mn">{{ m.name }}</span>
          <span v-if="m.alarmNow > 0" class="mb num">{{ m.alarmNow }}</span>
          <span v-else-if="m.faultNow > 0" class="mb fault num">{{ m.faultNow }}</span>
        </button>
      </div>
      <div class="strip-right">
        <SegmentedBar
          :model-value="mode"
          :items="[
            { value: 'overview', label: '单矿概览' },
            { value: 'points', label: '全矿测点', count: payload?.points?.length ?? null },
          ]"
          @update:model-value="(v) => $emit('set-mode', v, v === 'overview' ? 'all' : selectedType)"
        />
        <button type="button" class="tac-btn" @click="$emit('open-fans', { mineCode })">
          主备风机 ›
        </button>
        <button type="button" class="tac-btn" @click="$emit('open-alarms', { mineCode })">
          该矿报警记录 ›
        </button>
      </div>
    </div>

    <!-- 加载骨架屏 / 错误态 -->
    <div v-if="loading && !payload" class="mine-loading">
      <div class="hud-skel" style="height:178px" />
      <div class="sk-row">
        <div class="hud-skel" style="height:310px" />
        <div class="hud-skel" style="height:310px" />
      </div>
    </div>
    <div v-else-if="error && !payload" class="mine-error hud-panel">
      <EmptyState :title="error" sub="请检查平台服务连接或稍后重试" />
      <button type="button" class="tac-btn primary" @click="loadAll">重新加载</button>
    </div>

    <!-- ==================== 子视图 1：单矿概览 ==================== -->
    <div v-else-if="mode === 'overview' && payload" class="ov-grid">
      <!-- 左栏 60%：Hero 遥测总览 + 24h 气体波形 + 7 类传感器矩阵 -->
      <div class="ov-left">
        <!-- Hero 遥测面板 -->
        <section class="hero hud-panel hud-corner hud-grid-bg stagger-item" style="--si:0">
          <div class="hero-top">
            <TelemetryRing :rate="onlineRate" label="测点在线" :status="mineStatus" :size="108" />
            <div class="hero-meta">
              <div class="hero-r1">
                <h2 class="hero-name">{{ payload.mine.name }}</h2>
                <span class="hero-full">{{ payload.mine.fullName }}</span>
                <span class="st-pill" :class="mineStatus">{{ mineStatusLabel }}</span>
                <span class="region-tag">{{ regionLabel }}</span>
              </div>
              <div class="hero-r2">
                <span>井下分站 <b class="num">{{ payload.mine.stationsTotal }}</b> 台
                  <template v-if="payload.mine.stationsAbnormal">
                    （<i class="warn-txt">{{ payload.mine.stationsAbnormal }} 台备电/异常</i>）
                  </template>
                  <template v-else> · 全部正常</template>
                </span>
                <span class="sep">|</span>
                <span>最近上传 <b class="num">{{ shortTime(payload.mine.lastUpload) }}</b></span>
                <span class="sep">|</span>
                <span>测点规模 <b class="num">{{ payload.mine.sensorsOnline }}</b> / <span class="num">{{ payload.mine.sensorsTotal }}</span></span>
              </div>
              <!-- 4 格核心遥测卡 -->
              <div class="hero-kpis">
                <div class="hk">
                  <div class="hk-k">当前进行中</div>
                  <div class="hk-v num">
                    <span :class="{ red: payload.mine.ongoingAlarms > 0 }"><i>报</i>{{ payload.mine.ongoingAlarms }}</span>
                    <span :class="{ org: payload.mine.ongoingFaults > 0 }"><i>故</i>{{ payload.mine.ongoingFaults }}</span>
                  </div>
                </div>
                <div class="hk">
                  <div class="hk-k">近 24h 已恢复</div>
                  <div class="hk-v num">{{ payload.recentEnded.length }}<small>条</small></div>
                </div>
                <div
                  class="hk clickable"
                  :class="{ hot: isOver(payload.mine.ch4At) }"
                  :title="payload.mine.ch4At?.address || '点击查看甲烷最高点历史曲线'"
                  @click="jumpGasPeak('ch4')"
                >
                  <div class="hk-k">甲烷最高 <span class="jump">曲线 ›</span></div>
                  <div class="hk-v num">
                    {{ payload.mine.ch4At ? Number(payload.mine.ch4At.value).toFixed(2) : '—' }}<small>%</small>
                  </div>
                  <div class="hk-w">{{ payload.mine.ch4At?.address || '全矿当前为 0' }}</div>
                </div>
                <div
                  class="hk clickable"
                  :class="{ hot: isOver(payload.mine.coAt) }"
                  :title="payload.mine.coAt?.address || '点击查看 CO 最高点历史曲线'"
                  @click="jumpGasPeak('co')"
                >
                  <div class="hk-k">CO 最高 <span class="jump">曲线 ›</span></div>
                  <div class="hk-v num">
                    {{ payload.mine.coAt ? payload.mine.coAt.value : '—' }}<small>ppm</small>
                  </div>
                  <div class="hk-w">{{ payload.mine.coAt?.address || '全矿当前为 0' }}</div>
                </div>
              </div>
            </div>
          </div>
        </section>

        <!-- 24 小时气体浓度波形（甲烷 CH4 与一氧化碳 CO 左右双图同屏独立展示） -->
        <section class="gas-card hud-panel stagger-item" style="--si:1">
          <div class="sec-hd">
            <div class="ttl">
              近 24 小时全矿气体浓度峰值波形
              <span class="sub">甲烷与 CO 独立纵轴同屏对比 · 悬停看测点 · 点击直查曲线</span>
            </div>
          </div>
          <div class="gas-split">
            <div class="gas-pane">
              <div class="gp-hd">
                <span class="gp-tag"><i class="gp-dot ch4" />甲烷 CH4</span>
                <button
                  type="button"
                  class="peak-readout"
                  :class="{ clickable: !!ch4Peak.peak?.sensor }"
                  :disabled="!ch4Peak.peak?.sensor"
                  :title="ch4Peak.peak?.address ? `峰值测点：${ch4Peak.peak.address}（点击直查该测点 24h 曲线）` : ''"
                  @click="openTrendPeak('ch4', ch4Peak.peak)"
                >
                  24h 峰值 <b class="num" :class="{ over: ch4Peak.over }">{{ ch4Peak.text }}</b><small>%</small>
                  <template v-if="ch4Limit"> · 报警线 <span class="num">{{ ch4Limit }}</span></template>
                  <span v-if="ch4Peak.peak?.sensor" class="pk-go">查曲线 ›</span>
                </button>
              </div>
              <div ref="ch4ChartEl" class="gas-chart" :class="{ clickable: hasCh4Peak }" />
            </div>

            <div class="gas-pane">
              <div class="gp-hd">
                <span class="gp-tag"><i class="gp-dot co" />一氧化碳 CO</span>
                <button
                  type="button"
                  class="peak-readout"
                  :class="{ clickable: !!coPeak.peak?.sensor }"
                  :disabled="!coPeak.peak?.sensor"
                  :title="coPeak.peak?.address ? `峰值测点：${coPeak.peak.address}（点击直查该测点 24h 曲线）` : ''"
                  @click="openTrendPeak('co', coPeak.peak)"
                >
                  24h 峰值 <b class="num" :class="{ over: coPeak.over }">{{ coPeak.text }}</b><small>ppm</small>
                  <template v-if="coLimit"> · 报警线 <span class="num">{{ coLimit }}</span></template>
                  <span v-if="coPeak.peak?.sensor" class="pk-go">查曲线 ›</span>
                </button>
              </div>
              <div ref="coChartEl" class="gas-chart" :class="{ clickable: hasCoPeak }" />
            </div>
          </div>
        </section>

        <!-- 7 类重点传感器在线阵列（点击直达全矿测点筛选） -->
        <section class="kinds-card hud-panel stagger-item" style="--si:2">
          <div class="sec-hd">
            <div class="ttl">重点传感器在线情况</div>
            <span class="sub">点击任一分类直达全矿测点明细</span>
          </div>
          <div class="kinds-grid">
            <button
              v-for="k in kindCards"
              :key="k.kind"
              type="button"
              class="k-tile"
              :class="{ warn: k.total > 0 && k.online < k.total }"
              @click="openPointsForKind(k.kind)"
            >
              <div class="k-name">{{ k.label }}</div>
              <div class="k-num num">{{ k.online }}<small>/ {{ k.total }}</small></div>
              <div class="k-bar"><i :style="{ width: k.pct + '%' }" /></div>
            </button>
          </div>
        </section>
      </div>

      <!-- 右栏 40%：当前进行中报警 + 底部 3 页签智能信息坞（最近结束 / 异常线索 F / 突变试算 F0） -->
      <div class="ov-right">
        <section class="live-box hud-panel stagger-item" style="--si:1">
          <div class="sec-hd">
            <div class="ttl">
              当前进行中报警与故障
              <span v-if="payload.ongoing.length" class="st-pill alarm num">{{ payload.ongoing.length }} 条</span>
            </div>
            <span class="sub">与首页实时同步</span>
          </div>
          <div v-if="!payload.ongoing.length" class="live-calm">
            <EmptyState kind="calm" compact title="当前无进行中报警与故障" sub="全矿气体浓度与通风设施运行平稳" />
          </div>
          <div v-else class="live-list deck-scroll">
            <article
              v-for="a in payload.ongoing"
              :key="a.key"
              class="al-card"
              :class="[a.level === 'FAULT' ? 'fault' : 'alarm', { derived: a.unreported }]"
            >
              <div class="ac-r1">
                <span class="st-pill" :class="a.level === 'FAULT' ? 'fault' : 'alarm'">{{ formatAlarmTag(a.sensorTypeName, a.typeName) }}</span>
                <span v-if="a.source === 'PAIR_LOCAL_FAN' || a.source === 'PAIR_MAIN_FAN'" class="st-pill alarm">主备同停</span>
                <span v-else-if="a.unreported" class="st-pill alarm dashed">{{ a.source === 'STAT' ? '统计' : '实时值' }}</span>
                <span v-if="a.repeatCount > 1" class="st-pill cyan num">反复 {{ a.repeatCount }} 次</span>
                <span class="ac-dur num">已持续 {{ formatDur(a.durationSeconds) }}</span>
              </div>
              <div class="ac-r2">
                <div class="ac-addr" :title="a.address">{{ a.address }}</div>
                <div v-if="a.value != null" class="ac-val num">
                  {{ a.value }}<small>{{ unitClean(a.unit) }}</small>
                  <span v-if="a.alarmValue > 0" class="ac-lim">/ 限 {{ a.alarmValue }}</span>
                </div>
              </div>
              <div v-if="a.report && (a.report.reason || a.report.handle)" class="ac-rep">
                <div v-if="a.report.reason"><i class="rk">原因</i>{{ a.report.reason }}</div>
                <div v-if="a.report.handle"><i class="rk">处置</i>{{ a.report.handle }}<span v-if="a.report.addPeople" class="rp"> · {{ a.report.addPeople }}</span></div>
              </div>
              <div class="ac-ft">
                <span class="ac-tm num">开始于 {{ shortTime(a.start) }}</span>
                <button type="button" class="curve-link" @click="openAlarmCurve(a)">查看曲线 ›</button>
              </div>
            </article>
          </div>
        </section>

        <!-- 底部 3 页签智能信息坞 -->
        <section class="intel-dock hud-panel stagger-item" style="--si:2">
          <div class="dock-hd">
            <SegmentedBar
              v-model="intelTab"
              size="sm"
              :items="[
                { value: 'ended', label: '最近结束', count: payload.recentEnded.length },
                { value: 'anomaly', label: '异常线索', count: anomalies?.total ?? 0, countTone: anomalies?.highCount ? 'alarm' : 'fault' },
                { value: 'mutation', label: '突变试算', count: mutations?.total ?? 0 },
              ]"
            />
          </div>

          <!-- 页签 1：最近结束 -->
          <div v-if="intelTab === 'ended'" class="dock-body deck-scroll">
            <EmptyState v-if="!payload.recentEnded.length" compact title="近 24 小时暂无已结束报警" />
            <div v-for="e in payload.recentEnded" :key="e.key" class="end-row">
              <div class="er-r1">
                <span class="st-pill" :class="e.level === 'FAULT' ? 'fault' : 'alarm'">{{ formatAlarmTag(e.sensorTypeName, e.typeName) }}</span>
                <span v-if="e.source === 'PAIR_LOCAL_FAN' || e.source === 'PAIR_MAIN_FAN'" class="st-pill alarm">主备同停</span>
                <span v-else-if="e.unreported" class="st-pill alarm dashed">{{ e.source === 'STAT' ? '统计' : '实时值' }}</span>
                <span v-if="e.repeatCount > 1" class="rep-mini num">×{{ e.repeatCount }}</span>
                <span class="er-addr" :title="e.address">{{ e.address }}</span>
                <span v-if="e.value != null" class="er-val num">{{ e.value }}{{ unitClean(e.unit) }}</span>
              </div>
              <div v-if="e.report && (e.report.reason || e.report.handle)" class="er-rep">
                <span>{{ e.report.reason || e.report.handle }}</span>
                <span v-if="e.report.addPeople" class="who">（{{ e.report.addPeople }}）</span>
              </div>
              <div class="er-r2">
                <span class="num">{{ shortTime(e.start) }} → {{ shortTime(e.end) }} · 历时 {{ formatDur(e.durationSeconds) }}</span>
                <button type="button" class="curve-link" @click="openAlarmCurve(e)">±30m 曲线 ›</button>
              </div>
            </div>
          </div>

          <!-- 页签 2：F 异常线索（纯规则引擎） -->
          <div v-else-if="intelTab === 'anomaly'" class="dock-body deck-scroll">
            <div class="rule-bar">
              <button
                v-for="rf in ruleFilters"
                :key="rf.value"
                type="button"
                class="rf-chip"
                :class="{ active: anomalyRuleFilter === rf.value }"
                @click="anomalyRuleFilter = rf.value"
              >
                {{ rf.label }}
              </button>
              <button
                type="button"
                class="rule-toggle"
                :class="{ open: anomRuleOpen }"
                @click="anomRuleOpen = !anomRuleOpen"
              >
                {{ anomRuleOpen ? '收起规则 ▴' : '判定规则 ▾' }}
              </button>
            </div>
            <div v-if="anomRuleOpen" class="rule-drawer">
              <div class="rd-item">
                <b>读数死数</b>
                <span>模拟量持续收到新时间戳，但数值超过 <em>120 分钟</em>纹丝不动（甲烷/CO 正常 0 值基线自动豁免）。</span>
              </div>
              <div class="rd-item">
                <b>频繁断线</b>
                <span>近 24 小时内同一测点断线累计达 <em>5 次</em>及以上。</span>
              </div>
              <div class="rd-item">
                <b>反复越限</b>
                <span>近 24 小时内同一测点超限或断电累计达 <em>5 次</em>及以上。</span>
              </div>
              <div class="rd-item">
                <b>数据停传</b>
                <span>整矿上传中断，或矿井在线但单个测点超过 <em>120 分钟</em>无新读数。</span>
              </div>
              <div class="rd-item">
                <b>单机长停</b>
                <span>成对局扇/主扇中单台风机停机并报警超过 <em>30 分钟</em>，而同组备机正在运行（未触发同停报警），提醒安排检修。</span>
              </div>
            </div>
            <EmptyState v-if="!filteredAnomalies.length" kind="calm" compact title="当前无待核查异常线索" sub="死数、频繁断线、反复越限、数据停传与单机长停均正常" />
            <div v-for="item in filteredAnomalies" :key="item.uid || item.id" class="anom-card" :class="item.severity?.toLowerCase()">
              <div class="an-r1">
                <span class="st-pill" :class="item.severity === 'HIGH' ? 'alarm' : 'fault'">{{ item.ruleName }}</span>
                <span class="an-ttl">{{ item.title }}</span>
                <span class="an-tm num">{{ shortTime(item.occurredAt) }}</span>
              </div>
              <div class="an-det">{{ item.detail }}</div>
              <div class="an-ft">
                <span class="an-addr">{{ item.address || item.mineName }}</span>
                <button
                  v-if="item.sensor"
                  type="button"
                  class="curve-link"
                  @click="openFocusCurve(item.sensor, item.address, item.occurredAt, item.ruleName)"
                >
                  定位曲线 ›
                </button>
              </div>
            </div>
          </div>

          <!-- 页签 3：F0 突变试算（严格与正式报警隔离） -->
          <div v-else class="dock-body deck-scroll">
            <div class="trial-banner">
              <span class="st-pill cyan dashed">试算 · 不计报警</span>
              <span class="tb-txt">筛查未达报警线的异常飙升（读数突升 / 5分钟尖峰）</span>
              <button
                type="button"
                class="rule-toggle"
                :class="{ open: mutRuleOpen }"
                @click="mutRuleOpen = !mutRuleOpen"
              >
                {{ mutRuleOpen ? '收起规则 ▴' : '判定规则 ▾' }}
              </button>
            </div>
            <div v-if="mutRuleOpen" class="rule-drawer">
              <div class="rd-item">
                <b>读数突升 <small>每分钟原始读数 · 查近 6h</small></b>
                <span>相邻 5 分钟内读数突然上涨（甲烷 ≥ <em>0.20%</em> 或 CO ≥ <em>5 ppm</em>），且涨幅达到该测点前 30 分钟正常晃动幅度（去掉最高/最低四分之一后的波动范围）的 <em>3 倍</em>以上。</span>
              </div>
              <div class="rd-item">
                <b>5分钟尖峰 <small>5 分钟内最大值 · 查近 48h</small></b>
                <span>矿上按秒统计的 5 分钟最大值，比前后相邻两段均值高出甲烷 ≥ <em>0.20%</em> 或 CO ≥ <em>5 ppm</em>，且前后两段平稳——专门抓两次每分钟采点之间一闪而过的短时尖峰。</span>
              </div>
              <div class="rd-item muted">
                <b>统一排除</b>
                <span>前后 <em>15 分钟</em>内已触发正式超限/断电，或处于标校、断线、设备故障期间的，一律不计入突变；结果仅作通风复核参考，不计入正式报警。</span>
              </div>
            </div>
            <div v-if="mutations?.mineStatUnreliable" class="unreliable-note">
              提示：本矿 5 分钟统计数据存在重复/缺失，「5分钟尖峰」请结合 24h 原始曲线核对。
            </div>
            <EmptyState v-if="!mutations?.items?.length" kind="calm" compact title="近 7 日未筛出显著气体突变样本" />
            <div v-for="m in (mutations?.items || [])" :key="m.uid || m.id" class="mut-card">
              <div class="mu-r1">
                <span class="st-pill cyan" :title="mutationTip(m.type)">{{ m.typeName }}</span>
                <span class="st-pill" :class="m.gasKind === 'CH4' ? 'normal' : 'fault'">{{ m.gasKind }}</span>
                <span class="mu-delta num">
                  {{ fmtNum(m.baselineVal) }} → <b>{{ fmtNum(m.peakVal) }}</b>
                  <em>(+{{ fmtNum(m.deltaVal) }})</em>
                </span>
                <span class="an-tm num">{{ shortTime(m.eventTime) }}</span>
              </div>
              <div class="an-det">{{ m.detail }}</div>
              <div class="an-ft">
                <span class="an-addr">{{ m.address }}</span>
                <button
                  type="button"
                  class="curve-link"
                  @click="openFocusCurve(m.sensor, m.address, m.eventTime, m.typeName)"
                >
                  核对原始曲线 ›
                </button>
              </div>
            </div>
          </div>
        </section>
      </div>
    </div>

    <!-- ==================== 子视图 2：全矿测点矩阵 ==================== -->
    <div v-else-if="mode === 'points' && payload" class="pts-wrap">
      <!-- 顶部交互式分站遥测矩阵 -->
      <StationMatrix v-model="selectedStation" :stations="payload.stations" />

      <div class="pts-main">
        <!-- 左侧传感器分类导航树 -->
        <aside class="type-tree hud-panel deck-scroll">
          <div class="tree-hd">传感器类型</div>
          <button
            type="button"
            class="tree-item"
            :class="{ active: selectedType === 'all' }"
            @click="selectedType = 'all'"
          >
            <span class="tn">全部测点</span>
            <span class="tc num">{{ payload.points.length }}</span>
          </button>
          <button
            v-for="g in displayTypeGroups"
            :key="g.type"
            type="button"
            class="tree-item"
            :class="{ active: selectedType === g.type }"
            @click="selectedType = g.type"
          >
            <span class="tn">{{ g.displayName }}</span>
            <span class="t-badges">
              <i v-if="g.alarming" class="tb alarm num">{{ g.alarming }}</i>
              <i v-if="g.faulty" class="tb fault num">{{ g.faulty }}</i>
              <span class="tc num">{{ g.online }}/{{ g.total }}</span>
            </span>
          </button>
        </aside>

        <!-- 右侧高密度战术测点表格 -->
        <div class="pts-table-wrap hud-panel">
          <div class="pts-bar">
            <div class="st-filters">
              <button
                v-for="sf in statusFilters"
                :key="sf.value"
                type="button"
                class="sf-pill"
                :class="[sf.value, { active: statusFilter === sf.value }]"
                @click="statusFilter = sf.value"
              >
                {{ sf.label }}
                <span class="num">{{ sf.count }}</span>
              </button>
            </div>
            <div class="pts-search">
              <input
                v-model.trim="keyword"
                type="text"
                class="tac-input"
                style="width:230px"
                placeholder="搜索安装位置、测点编号..."
              />
              <span class="pts-cnt num">匹配 <b>{{ filteredPoints.length }}</b> 个测点</span>
            </div>
          </div>

          <div class="tbl-head">
            <span>状态</span>
            <span>类型</span>
            <span>安装位置 / 测点编号</span>
            <span class="r">实时读数</span>
            <span>报警 / 断电 / 复电限值</span>
            <span>最近刷新</span>
            <span class="r">操作</span>
          </div>

          <div class="tbl-body deck-scroll">
            <EmptyState v-if="!filteredPoints.length" title="当前筛选条件下无匹配测点" sub="可清除分站筛选、状态标签或搜索关键词" />
            <div
              v-for="p in filteredPoints"
              :key="p.code"
              class="tbl-row"
              :class="[p.statusState]"
              @click="openPointCurve(p)"
            >
              <span>
                <span class="st-pill" :class="p.statusState">{{ p.statusLabel }}</span>
              </span>
              <span class="c-type">{{ p.typeName }}</span>
              <span class="c-addr">
                <b :title="p.address">{{ p.address }}</b>
                <small class="num">{{ p.code }}</small>
              </span>
              <span class="c-val r num" :class="p.statusState">
                <template v-if="p.analog">
                  {{ p.value != null ? p.value : '—' }}<small v-if="p.value != null">{{ unitClean(p.unit) }}</small>
                </template>
                <template v-else>{{ p.stateText || '—' }}</template>
              </span>
              <span class="c-lim num">
                <template v-if="p.analog && (p.alarmMax || p.alarmMin || p.cutoffMax)">
                  <span v-if="p.alarmMax">报 {{ p.alarmMax }}</span>
                  <span v-if="p.alarmMin">下限 {{ p.alarmMin }}</span>
                  <span v-if="p.cutoffMax">断 {{ p.cutoffMax }}</span>
                  <span v-if="p.recoverMax">复 {{ p.recoverMax }}</span>
                </template>
                <template v-else><i class="dim">—</i></template>
              </span>
              <span class="c-tm num">{{ shortTime(p.valueTime) }}</span>
              <span class="r">
                <button type="button" class="curve-link" @click.stop="openPointCurve(p)">历史曲线 ›</button>
              </span>
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, watch, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { echarts, tooltipStyle } from '../../utils/echarts'
import { REGIONS } from '../../config/mines'
import { fetchMinePoints, fetchMineAnomalies, fetchMineMutations } from '../../api/drill'
import { duration } from '../../utils/format'
import { computeAlarmWindow, parseWallMs, fmtWallMs, beijingNowMs, formatAlarmTag } from '../../utils/historyWindow'
import SegmentedBar from './ui/SegmentedBar.vue'
import TelemetryRing from './ui/TelemetryRing.vue'
import StationMatrix from './ui/StationMatrix.vue'
import EmptyState from './ui/EmptyState.vue'

const props = defineProps({
  mineCode: { type: String, required: true },
  mode: { type: String, default: 'overview' },
  initialTab: { type: String, default: 'ended' },
  initialFilterType: { type: String, default: 'all' },
  screenData: { type: Object, default: null },
  mock: Boolean,
})
const emit = defineEmits(['switch-mine', 'set-mode', 'open-history', 'open-alarms', 'open-fans', 'auth-lost'])

const loading = ref(false)
const error = ref('')
const payload = ref(null)
const anomalies = ref(null)
const mutations = ref(null)

const intelTab = ref(props.initialTab || 'ended')
const anomalyRuleFilter = ref('ALL')
const anomRuleOpen = ref(false)
const mutRuleOpen = ref(false)
const selectedStation = ref('')
const selectedType = ref(props.initialFilterType || 'all')
const statusFilter = ref('all')
const keyword = ref('')

const authorizedMines = computed(() => props.screenData?.mines || [])

const KIND_META = [
  { kind: 'CH4', label: '甲烷', types: ['0001', '0011', '0043', '0044'] },
  { kind: 'CO', label: '一氧化碳', types: ['0004'] },
  { kind: 'O2', label: '氧气', types: ['0012'] },
  { kind: 'TEMP', label: '温度', types: ['0003'] },
  { kind: 'LOCAL_FAN', label: '局部通风机', types: ['1001'] },
  { kind: 'MAIN_FAN', label: '主要通风机', types: ['1010'] },
  { kind: 'DOOR', label: '风门', types: ['1002'] },
]

const ruleFilters = [
  { value: 'ALL', label: '全部线索' },
  { value: 'SINGLE_FAN_LONG_STOP', label: '单机长停' },
  { value: 'REPEATED_OVER', label: '反复越限' },
  { value: 'FREQUENT_BREAK', label: '频繁断线' },
  { value: 'DEAD_VALUE', label: '读数死数' },
  { value: 'FAN_STOP_GAS_RISE', label: '停风瓦斯抬升' },
  { value: 'UPLOAD_BLACKOUT', label: '数据停传' },
]

const onlineRate = computed(() => {
  const m = payload.value?.mine
  if (!m || !m.sensorsTotal) return 0
  return (m.sensorsOnline / m.sensorsTotal) * 100
})

const mineStatus = computed(() => {
  const m = payload.value?.mine
  if (!m) return 'normal'
  if (m.offline) return 'offline'
  if (m.ongoingAlarms > 0) return 'alarm'
  if (m.ongoingFaults > 0) return 'fault'
  return 'normal'
})
const mineStatusLabel = computed(() => ({
  normal: '运行正常',
  alarm: `报警中 (${payload.value?.mine?.ongoingAlarms})`,
  fault: `设备故障 (${payload.value?.mine?.ongoingFaults})`,
  offline: '矿井离线',
}[mineStatus.value] || '正常'))

const regionLabel = computed(() => {
  const key = payload.value?.mine?.region
  return REGIONS[key]?.name || key || ''
})

const kindCards = computed(() => {
  const map = new Map((payload.value?.mine?.kinds || []).map((k) => [k.kind, k]))
  return KIND_META.map((km) => {
    const d = map.get(km.kind) || { total: 0, online: 0 }
    return {
      ...km,
      total: d.total,
      online: d.online,
      pct: d.total ? Math.round((d.online / d.total) * 100) : 100,
    }
  })
})

const ch4Series = computed(() => payload.value?.mine?.ch4Trend || [])
const coSeries = computed(() => payload.value?.mine?.coTrend || [])
const ch4Peaks = computed(() => payload.value?.mine?.ch4TrendPeaks || [])
const coPeaks = computed(() => payload.value?.mine?.coTrendPeaks || [])
const hasCh4Peak = computed(() => ch4Peaks.value.some((p) => !!p?.sensor))
const hasCoPeak = computed(() => coPeaks.value.some((p) => !!p?.sensor))
const ch4Limit = computed(() => {
  const m = payload.value?.mine
  return !m ? null : (m.ch4At?.alarm > 0 ? m.ch4At.alarm : 1.0)
})
const coLimit = computed(() => {
  const m = payload.value?.mine
  return !m ? null : (m.coAt?.alarm > 0 ? m.coAt.alarm : 24)
})
function calcGasPeak(kind, list, peaks, limit) {
  let max = -Infinity
  let maxIdx = -1
  for (let i = 0; i < list.length; i++) {
    const x = list[i]
    if (x != null && x >= max) {
      max = x
      maxIdx = i
    }
  }
  if (maxIdx < 0) return { text: '—', over: false, peak: null }
  const over = limit != null && max >= limit
  return {
    text: kind === 'ch4' ? max.toFixed(2) : String(Math.round(max * 10) / 10),
    over,
    peak: peaks[maxIdx] || null,
  }
}
const ch4Peak = computed(() => calcGasPeak('ch4', ch4Series.value, ch4Peaks.value, ch4Limit.value))
const coPeak = computed(() => calcGasPeak('co', coSeries.value, coPeaks.value, coLimit.value))

const SUBTYPE_HINT = {
  '0001': '低浓',
  '0043': '高低浓',
  '0044': '激光',
  '0011': '抽采',
}

const displayTypeGroups = computed(() => {
  const list = payload.value?.typeGroups || []
  const counts = new Map()
  for (const g of list) counts.set(g.name, (counts.get(g.name) || 0) + 1)
  return list.map((g) => {
    const dup = (counts.get(g.name) || 0) > 1
    const hint = SUBTYPE_HINT[g.type] || g.type
    return { ...g, displayName: dup ? `${g.name} (${hint})` : g.name }
  })
})

const filteredAnomalies = computed(() => {
  const list = anomalies.value?.items || []
  if (anomalyRuleFilter.value === 'ALL') return list
  return list.filter((i) => i.rule === anomalyRuleFilter.value)
})

// 全矿测点筛选
const pointsInScope = computed(() => {
  const all = payload.value?.points || []
  return all.filter((p) => {
    if (selectedStation.value && p.station !== selectedStation.value) return false
    if (selectedType.value && selectedType.value !== 'all') {
      if (selectedType.value.startsWith('KIND:')) {
        const km = KIND_META.find((x) => x.kind === selectedType.value.slice(5))
        if (km && !km.types.includes(p.type)) return false
      } else if (p.type !== selectedType.value) {
        return false
      }
    }
    return true
  })
})

const statusFilters = computed(() => {
  const list = pointsInScope.value
  const c = { alarm: 0, fault: 0, calibrate: 0, offline: 0, normal: 0 }
  for (const p of list) {
    if (c[p.statusState] != null) c[p.statusState]++
  }
  return [
    { value: 'all', label: '全部', count: list.length },
    { value: 'alarm', label: '报警', count: c.alarm },
    { value: 'fault', label: '故障', count: c.fault },
    { value: 'calibrate', label: '标校', count: c.calibrate },
    { value: 'offline', label: '离线', count: c.offline },
    { value: 'normal', label: '正常', count: c.normal },
  ]
})

const filteredPoints = computed(() => {
  const kw = keyword.value.toLowerCase()
  const rank = { alarm: 0, fault: 1, calibrate: 2, offline: 3, normal: 4 }
  return pointsInScope.value
    .filter((p) => {
      if (statusFilter.value !== 'all' && p.statusState !== statusFilter.value) return false
      if (kw && !`${p.address} ${p.code} ${p.typeName}`.toLowerCase().includes(kw)) return false
      return true
    })
    .sort((a, b) => {
      const dr = (rank[a.statusState] ?? 9) - (rank[b.statusState] ?? 9)
      if (dr !== 0) return dr
      if (a.analog && b.analog) {
        const av = a.value ?? -Infinity
        const bv = b.value ?? -Infinity
        if (av !== bv) return bv - av
      }
      return 0
    })
})

function isOver(g) { return !!(g && g.alarm > 0 && g.value >= g.alarm) }
function unitClean(u) { return u === '%CH4' ? '%' : (u || '') }
function shortTime(ts) { return ts ? ts.slice(5, 16) : '—' }
function formatDur(sec) { return sec == null ? '—' : duration(sec) }
function fmtNum(v) { return v == null ? '—' : (Math.abs(v) < 5 ? Number(v).toFixed(2) : Number(v).toFixed(1)) }
function mutationTip(type) {
  if (type === 'A_JUMP') return '每分钟原始读数在 5 分钟内突然上涨（甲烷 ≥0.20% 或 CO ≥5ppm，且超过平时晃动幅度的 3 倍），前后 15 分钟未触发报警'
  if (type === 'B_SPIKE') return '矿上 5 分钟统计中的最大值突然冒尖（较前后两段高出甲烷 ≥0.20% 或 CO ≥5ppm），用于捕捉两次采点之间一闪而过的短时尖峰'
  return ''
}

function openPointCurve(p) {
  emit('open-history', {
    mineCode: props.mineCode,
    mineName: payload.value?.mine?.name || '',
    sensor: p.code,
    address: p.address,
    preset: '24h',
  })
}

function openAlarmCurve(a) {
  const { from, to } = computeAlarmWindow(a, props.screenData?.updateTime)
  emit('open-history', {
    mineCode: props.mineCode,
    mineName: payload.value?.mine?.name || '',
    sensor: a.sensor,
    address: a.address,
    from,
    to,
    focusTime: a.start,
    focusLabel: formatAlarmTag(a.sensorTypeName, a.typeName),
    alarmWindow: true,
    preset: 'alarm',
  })
}

function openFocusCurve(sensor, address, focusTime, focusLabel) {
  const focusMs = parseWallMs(focusTime)
  const refNow = parseWallMs(props.screenData?.updateTime)
  const nowMs = Number.isFinite(refNow) ? refNow : beijingNowMs()
  let from = null
  let to = null
  if (Number.isFinite(focusMs)) {
    const endMs = Math.max(focusMs + 60 * 1000, Math.min(nowMs, focusMs + 120 * 60 * 1000))
    from = fmtWallMs(focusMs - 180 * 60 * 1000)
    to = fmtWallMs(endMs)
  }
  emit('open-history', {
    mineCode: props.mineCode,
    mineName: payload.value?.mine?.name || '',
    sensor,
    address,
    from,
    to,
    focusTime,
    focusLabel,
    preset: from && to ? 'custom' : '24h',
  })
}

function jumpGasPeak(kind) {
  const m = payload.value?.mine
  const g = kind === 'ch4' ? m?.ch4At : m?.coAt
  const targetTypes = kind === 'ch4' ? ['0001', '0011', '0043', '0044'] : ['0004']
  const fallback = payload.value?.points?.find((p) => targetTypes.includes(p.type))
  const sensor = g?.sensor || fallback?.code
  if (!sensor) return
  emit('open-history', {
    mineCode: props.mineCode,
    mineName: m?.name || '',
    sensor,
    address: g?.address || fallback?.address || sensor,
    preset: '24h',
  })
}

function openPointsForKind(kind) {
  const km = KIND_META.find((x) => x.kind === kind)
  const firstPresent = km && payload.value?.typeGroups?.find((g) => km.types.includes(g.type))
  selectedType.value = firstPresent ? firstPresent.type : `KIND:${kind}`
  statusFilter.value = 'all'
  emit('set-mode', 'points', selectedType.value)
}

// ---- 数据拉取（silent=true 时静默同步首页 10s 刷新与报警时刻，不闪骨架屏） ----
let reqSeq = 0
async function loadAll(silent = false) {
  const seq = ++reqSeq
  if (!silent) {
    loading.value = true
    error.value = ''
  }
  try {
    const [pts, an, mu] = await Promise.all([
      fetchMinePoints(props.mineCode, props.mock, props.screenData),
      fetchMineAnomalies(props.mineCode, props.mock, props.screenData).catch(() => ({ total: 0, highCount: 0, mediumCount: 0, items: [] })),
      fetchMineMutations(props.mineCode, props.mock, props.screenData).catch(() => ({ trialOnly: true, total: 0, items: [] })),
    ])
    if (seq !== reqSeq) return
    payload.value = pts
    anomalies.value = an
    mutations.value = mu
    await nextTick()
    renderGasCharts()
  } catch (e) {
    if (seq !== reqSeq) return
    if (e.name === 'AuthLost') {
      emit('auth-lost', e.code)
      return
    }
    if (!silent) error.value = e.message || '加载单矿数据失败'
  } finally {
    if (seq === reqSeq && !silent) loading.value = false
  }
}

// ---- 24h 气体双波形 ECharts（左甲烷 CH4，右一氧化碳 CO） ----
const ch4ChartEl = ref(null)
const coChartEl = ref(null)
let ch4Chart = null
let coChart = null
let lastPeakClickAt = 0

function hourLabels(len) {
  const baseStr = payload.value?.mine?.dataTime || props.screenData?.updateTime
  const base = baseStr ? new Date(baseStr.replace(' ', 'T')) : new Date()
  base.setMinutes(0, 0, 0)
  return Array.from({ length: len }, (_, i) => {
    const t = new Date(base.getTime() - (len - 1 - i) * 3600000)
    return `${String(t.getHours()).padStart(2, '0')}:00`
  })
}

function openTrendPeak(kind, pk) {
  if (!pk?.sensor) return
  const nowClick = Date.now()
  if (nowClick - lastPeakClickAt < 300) return
  lastPeakClickAt = nowClick
  const m = payload.value?.mine
  const unit = kind === 'ch4' ? '%' : 'ppm'
  const valTxt = kind === 'ch4' ? Number(pk.value).toFixed(2) : Number(pk.value).toFixed(1)
  emit('open-history', {
    mineCode: props.mineCode,
    mineName: m?.name || '',
    sensor: pk.sensor,
    address: pk.address || pk.sensor,
    focusTime: pk.time || null,
    focusLabel: `${kind === 'ch4' ? '甲烷' : 'CO'}峰值 ${valTxt}${unit}`,
    preset: '24h',
  })
}

function bindGasClick(chart, kind, peaksRef) {
  const onTap = (params) => {
    const pt = [params.offsetX, params.offsetY]
    if (!chart.containPixel('grid', pt)) return
    const coord = chart.convertFromPixel({ seriesIndex: 0 }, pt)
    const idx = Array.isArray(coord) ? Math.round(coord[0]) : -1
    const peaks = peaksRef.value
    if (idx < 0 || idx >= peaks.length) return
    openTrendPeak(kind, peaks[idx])
  }
  chart.getZr().on('click', onTap)
  chart.getZr().on('dblclick', onTap)
}

function renderOneGasChart(chart, kind, d, peaks, limit) {
  const labels = hourLabels(d.length || 24)
  const unit = kind === 'ch4' ? '%' : 'ppm'
  const vals = d.filter((v) => v != null)
  const dataMax = vals.length ? Math.max(...vals) : 0
  const showLimit = limit != null && (kind === 'co' || dataMax >= limit * 0.4)
  const rawMax = showLimit
    ? Math.max(dataMax * 1.22, limit * 1.2)
    : Math.max(kind === 'ch4' ? 0.35 : 10, dataMax * 1.32)
  const yMax = rawMax <= 1 ? Math.ceil(rawMax * 10) / 10
    : rawMax <= 10 ? Math.ceil(rawMax)
      : rawMax <= 100 ? Math.ceil(rawMax / 10) * 10
        : Math.ceil(rawMax / 20) * 20
  const baseColor = kind === 'ch4' ? '#22e4ff' : '#38c7ff'

  chart.setOption({
    animationDuration: 460,
    grid: { left: 40, right: 14, top: 18, bottom: 24 },
    tooltip: {
      ...tooltipStyle,
      trigger: 'axis',
      axisPointer: { type: 'line', lineStyle: { color: 'rgba(34, 228, 255, 0.5)', width: 1 } },
      formatter: (ps) => {
        const p = ps[0]
        if (!p) return ''
        const v = p.value
        if (v == null || v === '-') return `<div style="color:#8fb0d2">${p.axisValue} · 无数据</div>`
        const over = limit != null && v >= limit
        const txt = kind === 'ch4' ? Number(v).toFixed(2) : Number(v).toFixed(1)
        const pk = peaks[p.dataIndex]
        const addrHtml = pk?.address
          ? `<div style="color:#dff3ff;font-size:12.5px;margin-top:4px;max-width:260px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap">测点：${pk.address}</div>`
          : ''
        const clickHtml = pk?.sensor
          ? `<div style="color:#6ee4ff;font-size:11.5px;margin-top:4px">点击直查该测点 24h 曲线 ›</div>`
          : ''
        return `<div style="font-size:13px">
          <div style="color:#8fb0d2;margin-bottom:3px">${p.axisValue} ${kind === 'ch4' ? '甲烷' : 'CO'}最高值</div>
          <div><b style="font-family:var(--num);font-size:18px;color:${over ? '#ff6b7f' : baseColor}">${txt}</b> ${unit}
          ${over ? '<span style="color:#ff6b7f;margin-left:6px">超限</span>' : ''}</div>
          ${addrHtml}
          ${limit ? `<div style="color:#6f8aa8;font-size:12px;margin-top:2px">参考报警值 ${limit} ${unit}</div>` : ''}
          ${clickHtml}
        </div>`
      },
    },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: labels,
      axisLine: { lineStyle: { color: 'rgba(79, 216, 255, 0.22)' } },
      axisTick: { show: false },
      axisLabel: { color: '#7f9cbd', fontSize: 11, fontFamily: 'var(--num)', interval: 5 },
    },
    yAxis: {
      type: 'value',
      min: 0,
      max: Number(yMax.toFixed(2)),
      splitNumber: 4,
      axisLabel: { color: '#7f9cbd', fontSize: 11, fontFamily: 'var(--num)' },
      splitLine: { lineStyle: { color: 'rgba(79, 216, 255, 0.08)', type: 'dashed' } },
    },
    visualMap: {
      show: false,
      seriesIndex: 0,
      dimension: 1,
      pieces: [
        { gte: -1, lt: limit ?? 1e6, color: baseColor },
        { gte: limit ?? 1e6, lte: 1e7, color: '#ff3d57' },
      ],
    },
    series: [{
      type: 'line',
      smooth: 0.35,
      symbol: 'circle',
      symbolSize: 5,
      showSymbol: false,
      data: d,
      lineStyle: { width: 2, shadowColor: 'rgba(34, 228, 255, 0.4)', shadowBlur: 6 },
      areaStyle: {
        color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
          { offset: 0, color: 'rgba(34, 228, 255, 0.28)' },
          { offset: 0.85, color: 'rgba(34, 228, 255, 0.03)' },
          { offset: 1, color: 'rgba(34, 228, 255, 0)' },
        ]),
      },
      markLine: showLimit ? {
        silent: true,
        symbol: 'none',
        label: { formatter: `报警线 ${limit}${unit}`, color: '#ff8091', fontSize: 10.5, position: 'insideEndTop' },
        lineStyle: { color: 'rgba(255, 61, 87, 0.65)', type: [4, 4], width: 1.2 },
        data: [{ yAxis: limit }],
      } : undefined,
    }],
  }, true)
}

function renderGasCharts() {
  if (props.mode !== 'overview') return
  if (ch4ChartEl.value) {
    if (!ch4Chart) {
      ch4Chart = echarts.init(ch4ChartEl.value)
      bindGasClick(ch4Chart, 'ch4', ch4Peaks)
    }
    renderOneGasChart(ch4Chart, 'ch4', ch4Series.value, ch4Peaks.value, ch4Limit.value)
  }
  if (coChartEl.value) {
    if (!coChart) {
      coChart = echarts.init(coChartEl.value)
      bindGasClick(coChart, 'co', coPeaks)
    }
    renderOneGasChart(coChart, 'co', coSeries.value, coPeaks.value, coLimit.value)
  }
}

function disposeChart() {
  if (ch4Chart) {
    ch4Chart.dispose()
    ch4Chart = null
  }
  if (coChart) {
    coChart.dispose()
    coChart = null
  }
}

watch(() => props.mineCode, () => {
  selectedStation.value = ''
  selectedType.value = 'all'
  statusFilter.value = 'all'
  keyword.value = ''
  loadAll(false)
})
watch(() => props.screenData?.updateTime, (ut, prev) => {
  if (ut && prev && ut !== prev && payload.value) loadAll(true)
})
watch(() => props.mode, async (m) => {
  if (m === 'overview') {
    await nextTick()
    renderGasCharts()
  } else {
    disposeChart()
  }
})
watch(() => props.initialFilterType, (t) => { if (t) selectedType.value = t })

onMounted(loadAll)
onBeforeUnmount(disposeChart)
</script>

<style scoped>
.mine-view {
  display: flex;
  flex-direction: column;
  gap: 12px;
  height: 100%;
  min-height: 0;
}

/* 顶部 11 矿速切条 */
.mine-strip {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 6px 10px;
  background: rgba(5, 16, 36, 0.8);
  border: 1px solid var(--deck-border);
  border-radius: 3px;
}
.strip-list {
  display: flex;
  align-items: center;
  gap: 5px;
  overflow-x: auto;
  flex: 1;
  min-width: 0;
}
.m-chip {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 28px;
  padding: 0 10px;
  font-family: var(--cn);
  font-size: 13px;
  color: var(--ink-3);
  background: rgba(9, 25, 50, 0.55);
  border: 1px solid rgba(79, 216, 255, 0.14);
  border-radius: 2px;
  cursor: pointer;
  white-space: nowrap;
  transition: color 0.16s, background 0.16s, border-color 0.16s, box-shadow 0.16s;
}
.m-chip .led { width: 6px; height: 6px; border-radius: 50%; background: var(--st-cyan); box-shadow: 0 0 6px var(--st-cyan); }
.m-chip.alarm .led { background: var(--st-alarm); box-shadow: 0 0 8px var(--st-alarm); }
.m-chip.fault .led { background: var(--st-fault); box-shadow: 0 0 7px var(--st-fault); }
.m-chip.offline .led { background: var(--st-off); box-shadow: none; }
.m-chip.unknown .led { background: transparent; border: 1.5px solid var(--data); box-shadow: none; }
.m-chip:hover { color: #fff; background: rgba(18, 48, 92, 0.72); border-color: rgba(79, 216, 255, 0.36); }
.m-chip.active {
  color: #ffffff;
  font-weight: 600;
  background: linear-gradient(180deg, rgba(34, 228, 255, 0.22), rgba(14, 52, 102, 0.65));
  border-color: var(--st-cyan);
  box-shadow: 0 0 14px rgba(34, 228, 255, 0.2);
}
.m-chip.active::after {
  content: '';
  position: absolute;
  left: 16%;
  right: 16%;
  bottom: -1px;
  height: 2px;
  background: var(--st-cyan);
  box-shadow: 0 0 8px var(--st-cyan);
}
.m-chip .mb {
  padding: 0 4px;
  font-size: 11px;
  line-height: 15px;
  border-radius: 2px;
  color: #ffd0d6;
  background: rgba(255, 61, 87, 0.3);
  border: 1px solid rgba(255, 61, 87, 0.55);
}
.m-chip .mb.fault { color: #ffd4a0; background: rgba(255, 154, 46, 0.25); border-color: rgba(255, 154, 46, 0.5); }
.strip-right { flex: none; display: flex; align-items: center; gap: 10px; }

.mine-loading { display: flex; flex-direction: column; gap: 14px; flex: 1; }
.sk-row { display: grid; grid-template-columns: 1.45fr 1fr; gap: 14px; }
.mine-error { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 12px; }

/* ==================== 概览模式 ==================== */
.ov-grid {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: 1.42fr 1fr;
  gap: 14px;
}
.ov-left, .ov-right {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
}

/* Hero 面板 */
.hero { padding: 16px 18px; }
.hero-top { display: flex; align-items: center; gap: 20px; }
.hero-meta { flex: 1; min-width: 0; }
.hero-r1 { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.hero-name {
  font-family: var(--title);
  font-size: 26px;
  font-weight: normal;
  letter-spacing: 3px;
  color: #ffffff;
  text-shadow: 0 0 18px rgba(34, 228, 255, 0.25);
}
.hero-full { font-size: 13px; color: var(--ink-3); }
.region-tag {
  margin-left: auto;
  padding: 2px 8px;
  font-size: 12px;
  color: var(--st-cyan-soft);
  background: rgba(34, 228, 255, 0.08);
  border: 1px solid rgba(79, 216, 255, 0.25);
  border-radius: 2px;
}
.hero-r2 {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 6px;
  font-size: 12.5px;
  color: var(--ink-3);
}
.hero-r2 b { color: var(--ink-1); font-weight: 600; }
.hero-r2 .sep { color: rgba(120, 170, 230, 0.25); }
.warn-txt { font-style: normal; color: var(--st-fault-soft); }

.hero-kpis {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-top: 12px;
}
.hk {
  padding: 9px 11px;
  background: rgba(4, 15, 32, 0.72);
  border: 1px solid rgba(79, 216, 255, 0.16);
  border-radius: 2px;
  transition: border-color 0.16s, background 0.16s, transform 0.14s;
}
.hk.clickable { cursor: pointer; }
.hk.clickable:hover {
  border-color: var(--st-cyan);
  background: rgba(12, 36, 70, 0.85);
  transform: translateY(-1px);
}
.hk.hot { border-color: rgba(255, 61, 87, 0.55); background: rgba(46, 10, 20, 0.55); }
.hk-k { display: flex; align-items: center; justify-content: space-between; font-size: 12px; color: var(--ink-3); }
.hk-k .jump { color: var(--st-cyan-soft); font-size: 11.5px; }
.hk-v {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-top: 4px;
  font-size: 24px;
  font-weight: 600;
  color: #f4faff;
}
.hk-v small { font-size: 12px; font-weight: 500; color: var(--ink-3); margin-left: 2px; }
.hk-v i { font-style: normal; font-family: var(--cn); font-size: 12px; color: var(--ink-3); margin-right: 3px; }
.hk-v .red { color: var(--st-alarm-hi); }
.hk-v .org { color: var(--st-fault-soft); }
.hk.hot .hk-v { color: var(--st-alarm-hi); }
.hk-w {
  margin-top: 2px;
  font-size: 11.5px;
  color: var(--ink-4);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 24h 气体双波形卡 */
.gas-card { flex: 1; min-height: 256px; display: flex; flex-direction: column; padding: 12px 14px 10px; }
.gas-card .ttl { display: flex; align-items: baseline; gap: 10px; }
.gas-card .ttl .sub { font-size: 11.5px; font-weight: 400; color: var(--ink-4); }
.gas-split {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 12px;
  margin-top: 6px;
}
.gas-pane {
  display: flex;
  flex-direction: column;
  min-height: 0;
  padding: 7px 10px 4px;
  background: rgba(4, 15, 32, 0.56);
  border: 1px solid rgba(79, 216, 255, 0.14);
  border-radius: 2px;
}
.gp-hd {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  margin-bottom: 2px;
}
.gp-tag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-1);
  white-space: nowrap;
}
.gp-dot { width: 7px; height: 7px; border-radius: 50%; }
.gp-dot.ch4 { background: #22e4ff; box-shadow: 0 0 6px #22e4ff; }
.gp-dot.co { background: #38c7ff; box-shadow: 0 0 6px #38c7ff; }
.peak-readout {
  display: inline-flex;
  align-items: baseline;
  gap: 3px;
  padding: 1px 6px;
  font-family: var(--cn);
  font-size: 12px;
  color: var(--ink-3);
  background: transparent;
  border: 1px solid transparent;
  border-radius: 2px;
  white-space: nowrap;
  transition: border-color 0.15s, background 0.15s;
}
.peak-readout.clickable { cursor: pointer; }
.peak-readout.clickable:hover {
  background: rgba(34, 228, 255, 0.12);
  border-color: rgba(79, 216, 255, 0.42);
}
.peak-readout .pk-go { margin-left: 4px; font-size: 11px; color: var(--st-cyan-soft); }
.peak-readout b { font-size: 15.5px; color: var(--st-cyan); margin: 0 1px; }
.peak-readout b.over { color: var(--st-alarm-hi); }
.gas-chart { flex: 1; min-height: 168px; width: 100%; }
.gas-chart.clickable { cursor: pointer; }

/* 7 类传感器矩阵 */
.kinds-card { flex: none; padding: 12px 16px 14px; }
.kinds-grid { display: grid; grid-template-columns: repeat(7, minmax(0, 1fr)); gap: 8px; }
.k-tile {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 9px 10px;
  text-align: left;
  font-family: var(--cn);
  background: rgba(6, 20, 42, 0.72);
  border: 1px solid rgba(79, 216, 255, 0.16);
  border-radius: 2px;
  cursor: pointer;
  transition: border-color 0.16s, background 0.16s, transform 0.14s;
}
.k-tile:hover { border-color: var(--st-cyan); background: rgba(14, 42, 82, 0.82); transform: translateY(-1px); }
.k-tile.warn { border-color: rgba(255, 154, 46, 0.45); }
.k-name { font-size: 12.5px; color: var(--ink-3); }
.k-num { font-size: 20px; font-weight: 600; color: #f4faff; }
.k-num small { font-size: 12px; color: var(--ink-4); margin-left: 2px; font-weight: 400; }
.k-tile.warn .k-num { color: var(--st-fault-soft); }
.k-bar { height: 2.5px; background: rgba(120, 170, 230, 0.14); border-radius: 2px; overflow: hidden; }
.k-bar i { display: block; height: 100%; background: linear-gradient(90deg, #22e4ff, #2ee8a5); }
.k-tile.warn .k-bar i { background: var(--st-fault); }

/* 右栏：进行中报警 */
.live-box {
  flex: none;
  max-height: 332px;
  display: flex;
  flex-direction: column;
  padding: 13px 15px 12px;
}
.live-list { display: flex; flex-direction: column; gap: 8px; overflow-y: auto; padding-right: 3px; }
.al-card {
  padding: 9px 11px 8px 13px;
  background: linear-gradient(90deg, rgba(255, 61, 87, 0.16), rgba(255, 61, 87, 0.03));
  border: 1px solid rgba(255, 61, 87, 0.3);
  border-left: 3px solid var(--st-alarm);
  border-radius: 2px;
}
.al-card.fault {
  background: linear-gradient(90deg, rgba(255, 154, 46, 0.14), rgba(255, 154, 46, 0.03));
  border-color: rgba(255, 154, 46, 0.3);
  border-left-color: var(--st-fault);
}
.al-card.derived { border-left-style: dashed; }
.ac-r1 { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.ac-dur { margin-left: auto; font-size: 12.5px; color: #f2ccd3; }
.ac-r2 { display: flex; align-items: baseline; justify-content: space-between; gap: 10px; margin-top: 5px; }
.ac-addr { flex: 1; min-width: 0; font-size: 13.5px; color: #f2f8ff; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.ac-val { flex: none; font-size: 20px; font-weight: 600; color: #ff8091; }
.al-card.fault .ac-val { color: var(--st-fault-soft); }
.ac-val small { font-size: 12px; margin-left: 2px; }
.ac-lim { font-size: 12px; color: var(--ink-3); margin-left: 4px; font-weight: 400; }
.ac-rep {
  margin-top: 6px;
  padding: 5px 8px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-2);
  background: rgba(4, 14, 30, 0.55);
  border-left: 2px solid rgba(79, 216, 255, 0.45);
}
.ac-rep .rk {
  font-style: normal;
  display: inline-block;
  margin-right: 6px;
  color: var(--st-cyan-soft);
}
.ac-rep .rp { color: var(--ink-3); }
.ac-ft { display: flex; align-items: center; justify-content: space-between; margin-top: 6px; font-size: 12px; color: var(--ink-3); }

/* 底部 3 页签智能信息坞 */
.intel-dock { flex: 1; min-height: 0; display: flex; flex-direction: column; padding: 12px 15px; }
.dock-hd { flex: none; margin-bottom: 10px; }
.dock-body { flex: 1; min-height: 0; overflow-y: auto; display: flex; flex-direction: column; gap: 7px; padding-right: 3px; }

.end-row {
  padding: 8px 10px;
  background: rgba(7, 20, 42, 0.62);
  border: 1px solid rgba(79, 216, 255, 0.12);
  border-radius: 2px;
  transition: border-color 0.15s, background 0.15s;
}
.end-row:hover { border-color: rgba(79, 216, 255, 0.32); background: rgba(12, 32, 64, 0.72); }
.er-r1 { display: flex; align-items: center; gap: 7px; }
.er-addr { flex: 1; min-width: 0; font-size: 13px; color: var(--ink-1); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.er-val { flex: none; font-size: 14px; font-weight: 600; color: var(--ink-2); }
.rep-mini { font-size: 11px; color: var(--st-cyan-soft); }
.er-rep { margin-top: 4px; font-size: 12px; color: var(--ink-3); line-height: 17px; }
.er-rep .who { color: var(--ink-4); }
.er-r2 { display: flex; align-items: center; justify-content: space-between; margin-top: 5px; font-size: 12px; color: var(--ink-4); }

/* F 异常线索 & F0 突变试算 */
.rule-bar { display: flex; flex-wrap: wrap; gap: 5px; margin-bottom: 2px; }
.rf-chip {
  height: 22px;
  padding: 0 8px;
  font-family: var(--cn);
  font-size: 11.5px;
  color: var(--ink-3);
  background: rgba(8, 24, 48, 0.65);
  border: 1px solid rgba(79, 216, 255, 0.16);
  border-radius: 2px;
  cursor: pointer;
}
.rf-chip:hover { color: #fff; border-color: var(--deck-border-hi); }
.rf-chip.active { color: #fff; background: rgba(34, 228, 255, 0.18); border-color: var(--st-cyan); }

.anom-card, .mut-card {
  padding: 8px 10px 8px 12px;
  background: rgba(7, 20, 44, 0.68);
  border: 1px solid rgba(79, 216, 255, 0.16);
  border-left: 2.5px solid var(--st-fault);
  border-radius: 2px;
}
.anom-card.high { border-left-color: var(--st-alarm); }
.mut-card { border-left: 2.5px dashed var(--st-cyan); }
.an-r1, .mu-r1 { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; }
.an-ttl { font-size: 13px; font-weight: 500; color: var(--ink-1); }
.an-tm { margin-left: auto; font-size: 12px; color: var(--ink-4); }
.an-det { margin-top: 4px; font-size: 12px; line-height: 18px; color: var(--ink-2); }
.an-ft { display: flex; align-items: center; justify-content: space-between; margin-top: 5px; font-size: 12px; }
.an-addr { color: var(--ink-4); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

.trial-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 9px;
  font-size: 12px;
  color: var(--ink-3);
  background: rgba(14, 38, 72, 0.45);
  border: 1px dashed rgba(79, 216, 255, 0.35);
  border-radius: 2px;
}
.tb-txt { flex: 1; min-width: 0; }
.rule-toggle {
  flex: none;
  margin-left: auto;
  height: 22px;
  padding: 0 8px;
  font-family: var(--cn);
  font-size: 11.5px;
  color: var(--st-cyan-soft);
  background: rgba(34, 228, 255, 0.1);
  border: 1px solid rgba(79, 216, 255, 0.34);
  border-radius: 2px;
  cursor: pointer;
  transition: background 0.15s, color 0.15s, border-color 0.15s;
}
.rule-toggle:hover, .rule-toggle.open {
  color: #fff;
  background: rgba(34, 228, 255, 0.22);
  border-color: var(--st-cyan);
}
.rule-drawer {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 9px 11px;
  font-size: 12px;
  line-height: 18px;
  color: var(--ink-2);
  background: rgba(6, 22, 48, 0.88);
  border: 1px solid rgba(79, 216, 255, 0.28);
  border-left: 2.5px solid var(--st-cyan);
  border-radius: 2px;
}
.rd-item { display: flex; flex-direction: column; gap: 2px; }
.rd-item b { font-size: 12px; font-weight: 600; color: var(--st-cyan-soft); }
.rd-item b small { margin-left: 6px; font-size: 11px; font-weight: 400; color: var(--ink-4); }
.rd-item em { font-style: normal; color: #fff; font-weight: 600; }
.rd-item.muted { padding-top: 6px; border-top: 1px dashed rgba(79, 216, 255, 0.18); color: var(--ink-3); }
.rd-item.muted b { color: var(--ink-2); }
.unreliable-note {
  padding: 6px 9px;
  font-size: 12px;
  color: var(--data-light);
  background: rgba(18, 22, 52, 0.72);
  border: 1px dashed var(--data-border);
  border-radius: 2px;
}
.mu-delta { font-size: 13px; color: var(--ink-2); }
.mu-delta b { color: var(--st-cyan); font-weight: 600; }
.mu-delta em { font-style: normal; color: var(--st-fault-soft); margin-left: 4px; }

.curve-link {
  flex: none;
  padding: 2px 8px;
  font-family: var(--cn);
  font-size: 12px;
  color: var(--st-cyan-soft);
  background: rgba(34, 228, 255, 0.1);
  border: 1px solid rgba(79, 216, 255, 0.32);
  border-radius: 2px;
  cursor: pointer;
  transition: background 0.15s, color 0.15s, border-color 0.15s;
}
.curve-link:hover { color: #fff; background: rgba(34, 228, 255, 0.24); border-color: var(--st-cyan); }

/* ==================== 全矿测点模式 ==================== */
.pts-wrap { flex: 1; min-height: 0; display: flex; flex-direction: column; gap: 10px; }
.pts-main { flex: 1; min-height: 0; display: grid; grid-template-columns: 232px minmax(0, 1fr); gap: 12px; }

.type-tree { display: flex; flex-direction: column; padding: 10px 8px; overflow-y: auto; }
.tree-hd { padding: 2px 8px 8px; font-size: 12px; letter-spacing: 1.5px; color: var(--ink-3); border-bottom: 1px solid var(--deck-border-subtle); margin-bottom: 6px; }
.tree-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 7px 9px;
  font-family: var(--cn);
  font-size: 13px;
  color: var(--ink-2);
  background: transparent;
  border: none;
  border-left: 2px solid transparent;
  border-radius: 2px;
  cursor: pointer;
  text-align: left;
  transition: background 0.14s, color 0.14s;
}
.tree-item:hover { background: rgba(34, 228, 255, 0.08); color: #fff; }
.tree-item.active { background: rgba(34, 228, 255, 0.16); border-left-color: var(--st-cyan); color: #fff; font-weight: 500; }
.t-badges { display: flex; align-items: center; gap: 5px; }
.tb { font-style: normal; padding: 0 4px; font-size: 11px; line-height: 15px; border-radius: 2px; }
.tb.alarm { color: #ffd0d6; background: rgba(255, 61, 87, 0.32); }
.tb.fault { color: #ffd4a0; background: rgba(255, 154, 46, 0.28); }
.tc { font-size: 12px; color: var(--ink-3); }

.pts-table-wrap { display: flex; flex-direction: column; min-height: 0; padding: 10px 12px; }
.pts-bar { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-bottom: 10px; flex-wrap: wrap; }
.st-filters { display: flex; align-items: center; gap: 5px; }
.sf-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 9px;
  font-family: var(--cn);
  font-size: 12.5px;
  color: var(--ink-3);
  background: rgba(6, 20, 42, 0.72);
  border: 1px solid var(--deck-border-subtle);
  border-radius: 2px;
  cursor: pointer;
  transition: color 0.15s, border-color 0.15s, background 0.15s;
}
.sf-pill:hover { color: #fff; border-color: var(--deck-border); }
.sf-pill.active { color: #fff; background: rgba(34, 228, 255, 0.18); border-color: var(--st-cyan); }
.sf-pill.alarm.active { background: rgba(255, 61, 87, 0.24); border-color: var(--st-alarm); color: #ffd0d6; }
.sf-pill.fault.active { background: rgba(255, 154, 46, 0.22); border-color: var(--st-fault); color: #ffd8ab; }
.sf-pill.calibrate.active { background: rgba(110, 168, 254, 0.2); border-color: var(--st-cal); }
.pts-search { display: flex; align-items: center; gap: 10px; }
.pts-cnt { font-size: 12.5px; color: var(--ink-3); }
.pts-cnt b { color: var(--st-cyan); }

.tbl-head, .tbl-row {
  display: grid;
  grid-template-columns: 88px 94px minmax(260px, 1.8fr) 128px 180px 120px 92px;
  align-items: center;
  gap: 10px;
  padding: 0 10px;
}
.tbl-head {
  flex: none;
  height: 32px;
  font-size: 12px;
  color: var(--ink-3);
  background: rgba(10, 30, 62, 0.65);
  border-top: 1px solid var(--deck-border);
  border-bottom: 1px solid var(--deck-border);
}
.tbl-head .r, .tbl-row .r { text-align: right; }
.tbl-body { flex: 1; min-height: 0; overflow-y: auto; }
.tbl-row {
  height: 44px;
  font-size: 13px;
  border-bottom: 1px solid rgba(79, 216, 255, 0.08);
  cursor: pointer;
  transition: background 0.14s;
}
.tbl-row:hover { background: var(--deck-surface-hover); }
.tbl-row.alarm { background: rgba(255, 61, 87, 0.08); }
.tbl-row.alarm:hover { background: rgba(255, 61, 87, 0.15); }
.tbl-row.fault { background: rgba(255, 154, 46, 0.06); }
.c-type { color: var(--ink-2); white-space: nowrap; }
.c-addr { display: flex; flex-direction: column; min-width: 0; }
.c-addr b { font-weight: 500; color: var(--ink-1); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.c-addr small { font-size: 11px; color: var(--ink-4); }
.c-val { font-size: 17px; font-weight: 600; color: #f4faff; }
.c-val small { font-size: 11.5px; font-weight: 400; color: var(--ink-3); margin-left: 2px; }
.c-val.alarm { color: var(--st-alarm-hi); text-shadow: 0 0 10px rgba(255, 61, 87, 0.45); }
.c-val.fault { color: var(--st-fault-soft); }
.c-val.calibrate { color: var(--st-cal); }
.c-val.offline { color: var(--st-off); }
.c-lim { display: flex; flex-wrap: wrap; gap: 6px; font-size: 12px; color: var(--ink-3); }
.c-lim .dim { font-style: normal; color: var(--ink-4); }
.c-tm { font-size: 12px; color: var(--ink-3); }
</style>

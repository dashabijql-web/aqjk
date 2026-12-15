package com.xkjt.aqjk.brief;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.xkjt.aqjk.anomaly.AnomalyService;
import com.xkjt.aqjk.anomaly.AnomalyService.AnomalyItem;
import com.xkjt.aqjk.auth.scope.AuthorizedMines;
import com.xkjt.aqjk.brief.BriefModels.AnomalyFact;
import com.xkjt.aqjk.brief.BriefModels.BriefContent;
import com.xkjt.aqjk.brief.BriefModels.BriefIndexItem;
import com.xkjt.aqjk.brief.BriefModels.BriefListView;
import com.xkjt.aqjk.brief.BriefModels.FactsPacket;
import com.xkjt.aqjk.brief.BriefModels.FanDualStopFact;
import com.xkjt.aqjk.brief.BriefModels.GasOverFact;
import com.xkjt.aqjk.brief.BriefModels.MineStatFact;
import com.xkjt.aqjk.brief.BriefStore.StoredBrief;
import com.xkjt.aqjk.config.AqjkProperties;
import com.xkjt.aqjk.config.AqjkProperties.Mine;
import com.xkjt.aqjk.oracle.DbTime;
import com.xkjt.aqjk.screen.AlarmEvent;
import com.xkjt.aqjk.screen.AlarmTally;
import com.xkjt.aqjk.screen.Codes;
import com.xkjt.aqjk.screen.CollectProperties;
import com.xkjt.aqjk.screen.DbSnapshot;
import com.xkjt.aqjk.screen.MineFacts;
import com.xkjt.aqjk.screen.ScreenCache;
import com.xkjt.aqjk.screen.SensorKind;
import com.xkjt.aqjk.screen.TallyProperties;

/**
 * E 每日安全简报编排与定时发布服务：
 * <ul>
 * <li>每日 07:30（北京时间）聚合昨日全集团确定性事实包，经大模型 + 四层防幻觉校验成文（未配模型或校验失败自动降级模板）；</li>
 * <li>若 07:30 当次事实采集失败，07:45 / 08:00 / 08:15 自动重试（最多 3 次），最后按已收记录模板兜底发布；</li>
 * <li>对外查询严格按 {@link AuthorizedMines} 过滤：全矿账号直读落盘简报，受限账号按授权矿实时裁剪事实包并以模板重绘，绝不泄露越权矿数据。</li>
 * </ul>
 */
@Service
public class BriefService {

    private static final Logger log = LoggerFactory.getLogger(BriefService.class);

    private final ScreenCache cache;
    private final AnomalyService anomalies;
    private final BriefStore store;
    private final BriefLlmClient llm;
    private final BriefProperties briefProps;
    private final CollectProperties collectProps;
    private final TallyProperties tallyProps;
    private final List<Mine> allMines;
    private final Map<String, Mine> mineMeta = new LinkedHashMap<>();

    private volatile LocalDate pendingRetryDate;
    private final AtomicInteger retryCount = new AtomicInteger();

    public BriefService(ScreenCache cache, AnomalyService anomalies, BriefStore store, BriefLlmClient llm,
            BriefProperties briefProps, CollectProperties collectProps, TallyProperties tallyProps,
            AqjkProperties aqjkProps) {
        this.cache = cache;
        this.anomalies = anomalies;
        this.store = store;
        this.llm = llm;
        this.briefProps = briefProps;
        this.collectProps = collectProps;
        this.tallyProps = tallyProps;
        this.allMines = aqjkProps.mines() == null ? List.of() : List.copyOf(aqjkProps.mines());
        for (Mine m : this.allMines) mineMeta.put(m.code(), m);
    }

    /** 开机 25 秒后检查昨日简报是否已归档；若首次部署尚无记录则自动补生并落盘，避免首日简报空窗。 */
    @Scheduled(initialDelay = 25_000L, fixedDelay = 86_400_000L)
    public void ensureYesterdayBriefOnStartup() {
        if (!briefProps.enabled() || !collectProps.enabled()) return;
        LocalDate yesterday = LocalDate.now(DbTime.ZONE).minusDays(1);
        if (!store.exists(yesterday.toString())) {
            tryPublish(yesterday, false);
        }
    }

    /** 每日 07:30（Asia/Shanghai）定时生成昨日安全简报。 */
    @Scheduled(cron = "0 30 7 * * *", zone = "Asia/Shanghai")
    public void scheduledDailyPublish() {
        if (!briefProps.enabled() || !collectProps.enabled()) return;
        LocalDate yesterday = LocalDate.now(DbTime.ZONE).minusDays(1);
        pendingRetryDate = yesterday;
        retryCount.set(0);
        tryPublish(yesterday, false);
    }

    /** 若 07:30 失败，在 07:45 / 08:00 / 08:15 自动重试（第 3 次强制模板兜底）。 */
    @Scheduled(cron = "0 45 7 * * *", zone = "Asia/Shanghai")
    public void retryAt0745() { retryIfNeeded(false); }

    @Scheduled(cron = "0 0 8 * * *", zone = "Asia/Shanghai")
    public void retryAt0800() { retryIfNeeded(false); }

    @Scheduled(cron = "0 15 8 * * *", zone = "Asia/Shanghai")
    public void retryAt0815() { retryIfNeeded(true); }

    private void retryIfNeeded(boolean finalFallback) {
        if (!briefProps.enabled() || !collectProps.enabled()) return;
        LocalDate target = pendingRetryDate;
        if (target == null || store.exists(target.toString())) {
            pendingRetryDate = null;
            return;
        }
        if (retryCount.incrementAndGet() <= 3) tryPublish(target, finalFallback);
    }

    private void tryPublish(LocalDate reportDate, boolean forceTemplate) {
        try {
            FactsPacket facts = buildFactsFromSnapshots(reportDate, cache.internalSnapshots());
            BriefContent content = forceTemplate
                    ? BriefTemplateWriter.write(facts)
                    : llm.generateValidated(facts).orElseGet(() -> BriefTemplateWriter.write(facts));
            store.save(facts, content, System.currentTimeMillis());
            pendingRetryDate = null;
            log.info("每日安全简报 {} 发布完成（ai={}，报警 {} 次，故障 {} 次）",
                    reportDate, content.aiGenerated(), facts.alarmTotal(), facts.faultTotal());
        } catch (RuntimeException e) {
            log.warn("每日安全简报 {} 生成失败：{}", reportDate, e.toString());
        }
    }

    /** 主动为指定日期生成并保存简报（供运维或测试调用）。 */
    public BriefContent generateAndSave(LocalDate reportDate, List<DbSnapshot> snapshots) {
        FactsPacket facts = buildFactsFromSnapshots(reportDate, snapshots);
        BriefContent content = llm.generateValidated(facts).orElseGet(() -> BriefTemplateWriter.write(facts));
        store.save(facts, content, System.currentTimeMillis());
        return content;
    }

    /** 查询最近 30 天简报目录与最新一份（自动按账号权限范围裁剪）。 */
    public BriefListView listBriefs(AuthorizedMines scope, boolean allMinesUser, int limit) {
        List<StoredBrief> stored = store.listRecent(limit);
        List<BriefIndexItem> index = new ArrayList<>(stored.size());
        BriefContent latest = null;
        for (int i = 0; i < stored.size(); i++) {
            StoredBrief sb = stored.get(i);
            FactsPacket scopedFacts = allMinesUser ? sb.facts() : filterFacts(sb.facts(), scope.codes());
            BriefContent scopedBrief = allMinesUser ? sb.brief() : BriefTemplateWriter.write(scopedFacts);
            if (i == 0) latest = scopedBrief;
            index.add(new BriefIndexItem(sb.reportDate(), scopedBrief.headline(), scopedBrief.aiGenerated(),
                    scopedFacts.alarmTotal(), scopedFacts.faultTotal(),
                    scopedFacts.ch4OverCount() + scopedFacts.coOverCount(),
                    scopedFacts.missingMines() != null && !scopedFacts.missingMines().isEmpty()));
        }
        // 若首次上线本地库尚无历史落盘简报，即时按当前缓存的昨日事实合成一份预览（不空屏）
        if (latest == null) {
            LocalDate yesterday = LocalDate.now(DbTime.ZONE).minusDays(1);
            FactsPacket liveFacts = buildFactsFromSnapshots(yesterday, cache.snapshots(scope));
            latest = BriefTemplateWriter.write(liveFacts);
            index.add(new BriefIndexItem(yesterday.toString(), latest.headline(), false,
                    liveFacts.alarmTotal(), liveFacts.faultTotal(),
                    liveFacts.ch4OverCount() + liveFacts.coOverCount(),
                    !liveFacts.missingMines().isEmpty()));
        }
        return new BriefListView(index, latest);
    }

    /** 查询指定日期的简报（自动按账号权限范围裁剪）。 */
    public Optional<BriefContent> getBrief(AuthorizedMines scope, boolean allMinesUser, String reportDate) {
        return store.findByDate(reportDate).map(sb -> {
            if (allMinesUser) return sb.brief();
            return BriefTemplateWriter.write(filterFacts(sb.facts(), scope.codes()));
        });
    }

    /** 从各库内存快照与异常库聚合某自然日的确定性事实包。 */
    FactsPacket buildFactsFromSnapshots(LocalDate reportDate, List<DbSnapshot> snapshots) {
        LocalDateTime dayStart = reportDate.atStartOfDay();
        LocalDateTime dayEnd = dayStart.plusDays(1);
        LocalDateTime prevStart = dayStart.minusDays(1);
        LocalDateTime now = LocalDateTime.now(DbTime.ZONE).withNano(0);

        Map<String, List<AlarmEvent>> eventsByMine = new LinkedHashMap<>();
        List<String> missingMines = new ArrayList<>();
        List<String> dbNotes = new ArrayList<>();

        for (DbSnapshot snap : snapshots) {
            if (!snap.alarms().loaded()) dbNotes.add(snap.name() + "报警未载入");
            for (MineFacts mf : snap.mines().values()) {
                if (!mf.alarmsLoaded() || mf.events() == null) {
                    missingMines.add(mf.name());
                } else {
                    eventsByMine.put(mf.code(), mf.events());
                }
            }
        }

        int alarmTotal = 0, alarmPrev = 0, faultTotal = 0, faultPrev = 0;
        int ch4Over = 0, coOver = 0, pairLocal = 0, pairMain = 0;
        List<GasOverFact> gasOvers = new ArrayList<>();
        List<FanDualStopFact> fanDualStops = new ArrayList<>();
        List<MineStatFact> mineStats = new ArrayList<>();
        List<MineStatFact> surgeMines = new ArrayList<>();
        AlarmTally.Merge merge = tallyProps.merge();

        // 兜底补充本机 SQLite 里昨日落盘的局扇/主扇同停（防止超过内存事件窗时漏计）
        Map<String, List<AlarmEvent>> persistedPairByMine = new HashMap<>();
        if (cache != null && !eventsByMine.isEmpty()) {
            List<AlarmEvent> persistedPairs = cache.internalLoadPairEvents(new ArrayList<>(eventsByMine.keySet()), dayStart, dayEnd);
            for (AlarmEvent pe : persistedPairs) {
                if (!pe.start().isBefore(dayStart) && pe.start().isBefore(dayEnd)) {
                    persistedPairByMine.computeIfAbsent(pe.mine(), k -> new ArrayList<>()).add(pe);
                }
            }
        }

        for (Map.Entry<String, List<AlarmEvent>> e : eventsByMine.entrySet()) {
            String mc = e.getKey();
            Mine m = mineMeta.get(mc);
            String mName = m == null ? mc : m.name();
            String reg = m == null ? "" : m.region();

            Map<String, AlarmEvent> dayByKey = new LinkedHashMap<>();
            for (AlarmEvent ev : e.getValue()) {
                if (!ev.start().isBefore(dayStart) && ev.start().isBefore(dayEnd)) {
                    dayByKey.putIfAbsent(ev.key(), ev);
                }
            }
            for (AlarmEvent pe : persistedPairByMine.getOrDefault(mc, List.of())) {
                dayByKey.putIfAbsent(pe.key(), pe);
            }
            List<AlarmEvent> dayEvents = new ArrayList<>(dayByKey.values());
            List<AlarmEvent> prevEvents = e.getValue().stream()
                    .filter(ev -> !ev.start().isBefore(prevStart) && ev.start().isBefore(dayStart)).toList();

            List<AlarmTally.Run> dayRuns = AlarmTally.runs(dayEvents, dayEnd, merge, ev -> ev.level() == Codes.Level.ALARM || ev.level() == Codes.Level.FAULT);
            List<AlarmTally.Run> prevRuns = AlarmTally.runs(prevEvents, dayStart, merge, ev -> ev.level() == Codes.Level.ALARM || ev.level() == Codes.Level.FAULT);

            int mAlarm = 0, mFault = 0, mPrevAlarm = 0, mGas = 0;
            Map<String, List<AlarmEvent>> gasBySensor = new HashMap<>();
            Map<String, List<AlarmEvent>> pairByGroup = new LinkedHashMap<>();
            for (AlarmTally.Run r : dayRuns) {
                AlarmEvent first = r.members().get(0);
                if (first.level() == Codes.Level.ALARM) {
                    mAlarm++;
                    if (first.isPairFan()) {
                        if (first.isPairMain()) pairMain++;
                        else pairLocal++;
                        String gk = (first.isPairMain() ? "MAIN|" : "LOCAL|") + (first.address() == null ? first.sensor() : first.address());
                        pairByGroup.computeIfAbsent(gk, k -> new ArrayList<>()).addAll(r.members());
                    } else if (first.gas() != null && Codes.T_OVER.equals(first.type())) {
                        mGas++;
                        if (first.gas() == SensorKind.CH4) ch4Over++;
                        else if (first.gas() == SensorKind.CO) coOver++;
                        gasBySensor.computeIfAbsent(first.sensor(), k -> new ArrayList<>()).addAll(r.members());
                    }
                } else if (first.level() == Codes.Level.FAULT) {
                    mFault++;
                }
            }
            for (AlarmTally.Run r : prevRuns) {
                AlarmEvent first = r.members().get(0);
                if (first.level() == Codes.Level.ALARM) mPrevAlarm++;
                else if (first.level() == Codes.Level.FAULT) faultPrev++;
            }

            alarmTotal += mAlarm;
            alarmPrev += mPrevAlarm;
            faultTotal += mFault;

            double surgePct = mPrevAlarm > 0 ? ((mAlarm - mPrevAlarm) * 100.0 / mPrevAlarm) : (mAlarm >= 5 ? 100.0 : 0.0);
            MineStatFact ms = new MineStatFact(mc, mName, reg, mAlarm, mPrevAlarm, mFault, mGas, Math.round(surgePct * 10.0) / 10.0);
            mineStats.add(ms);
            if (surgePct >= 30.0 && mAlarm >= 3) surgeMines.add(ms);

            for (var ge : gasBySensor.entrySet()) {
                List<AlarmEvent> list = ge.getValue();
                AlarmEvent head = list.get(0);
                double peak = list.stream().map(AlarmEvent::maxValue).filter(v -> v != null).mapToDouble(Double::doubleValue).max().orElse(0.0);
                long durSec = list.stream().filter(ev -> ev.end() != null)
                        .mapToLong(ev -> Math.max(0, Duration.between(ev.start(), ev.end()).getSeconds())).sum();
                String reason = list.stream().map(AlarmEvent::report).filter(r -> r != null && r.reason() != null)
                        .map(AlarmEvent.MineReport::reason).findFirst().orElse(null);
                gasOvers.add(new GasOverFact(mc, mName, head.sensor(), head.address() == null ? head.sensor() : head.address(),
                        head.gas() == SensorKind.CH4 ? "甲烷" : "CO",
                        Math.round(peak * 100.0) / 100.0,
                        head.gas() == SensorKind.CH4 ? "%CH4" : "ppm",
                        (int) Math.max(1, Math.round(durSec / 60.0)),
                        list.size(), reason));
            }

            for (List<AlarmEvent> plist : pairByGroup.values()) {
                AlarmEvent head = plist.get(0);
                long durSec = plist.stream()
                        .mapToLong(ev -> {
                            LocalDateTime end = ev.end() != null ? ev.end() : (now.isBefore(dayEnd) ? now : dayEnd);
                            return Math.max(0L, Duration.between(ev.start(), end).getSeconds());
                        }).sum();
                LocalDateTime latest = plist.stream().map(AlarmEvent::start).max(Comparator.naturalOrder()).orElse(head.start());
                String kindName = head.isPairMain() ? "主扇同停" : "局扇同停";
                String addr = head.address() == null || head.address().isBlank() ? head.sensor() : head.address();
                fanDualStops.add(new FanDualStopFact(mc, mName, head.sensor(), addr, kindName,
                        (int) Math.max(1, Math.round(durSec / 60.0)),
                        plist.size(), DbTime.fmt(latest).substring(11, 16)));
            }
        }

        fanDualStops.sort(Comparator.comparing((FanDualStopFact f) -> !"主扇同停".equals(f.fanKindName()))
                .thenComparingInt(FanDualStopFact::durationMinutes).reversed()
                .thenComparingInt(FanDualStopFact::count).reversed());
        gasOvers.sort(Comparator.comparingDouble(GasOverFact::peakValue).reversed());
        mineStats.sort(Comparator.comparingInt(MineStatFact::alarmCount).reversed());
        surgeMines.sort(Comparator.comparingDouble(MineStatFact::surgePct).reversed());

        List<String> targetMines = new ArrayList<>(eventsByMine.keySet());
        List<AnomalyFact> topAnoms = anomalies.topFindingsForBrief(targetMines, 5).stream()
                .map(a -> new AnomalyFact(a.mine(), a.mineName(), a.sensor(), a.address(),
                        a.rule(), a.ruleName(), a.severity(), a.title(), a.metricValue(), a.metricUnit()))
                .toList();

        String healthNote = dbNotes.isEmpty() ? "三库数据采集正常，已自动合并短时反复报警并过滤单台风机正常切换。" : "提示：" + String.join("；", dbNotes) + "。";
        int avg7Alarm = (alarmTotal + alarmPrev) / 2;
        int avg7Fault = (faultTotal + faultPrev) / 2;

        return new FactsPacket(reportDate.toString(), DbTime.fmt(now),
                alarmTotal, alarmPrev, avg7Alarm, faultTotal, faultPrev, avg7Fault,
                ch4Over, coOver, List.copyOf(gasOvers), List.copyOf(mineStats), List.copyOf(surgeMines),
                topAnoms, List.copyOf(missingMines), healthNote,
                pairLocal, pairMain, List.copyOf(fanDualStops));
    }

    /** 权限裁剪：将全集团事实包严格收缩至受限账号允许访问的矿集合，杜绝越权泄露。 */
    static FactsPacket filterFacts(FactsPacket all, Set<String> allowedMines) {
        List<MineStatFact> ms = all.mineStats() == null ? List.of()
                : all.mineStats().stream().filter(m -> allowedMines.contains(m.mine())).toList();
        List<MineStatFact> surge = all.surgeMines() == null ? List.of()
                : all.surgeMines().stream().filter(m -> allowedMines.contains(m.mine())).toList();
        List<GasOverFact> gas = all.gasOvers() == null ? List.of()
                : all.gasOvers().stream().filter(g -> allowedMines.contains(g.mine())).toList();
        List<FanDualStopFact> fans = all.fanDualStops() == null ? List.of()
                : all.fanDualStops().stream().filter(f -> allowedMines.contains(f.mine())).toList();
        List<AnomalyFact> anoms = all.topAnomalies() == null ? List.of()
                : all.topAnomalies().stream().filter(a -> allowedMines.contains(a.mine())).toList();

        int alarm = ms.stream().mapToInt(MineStatFact::alarmCount).sum();
        int prevAlarm = ms.stream().mapToInt(MineStatFact::prevAlarmCount).sum();
        int fault = ms.stream().mapToInt(MineStatFact::faultCount).sum();
        int ch4 = (int) gas.stream().filter(g -> "甲烷".equals(g.gasName())).count();
        int co = (int) gas.stream().filter(g -> "CO".equals(g.gasName())).count();
        int pairLocal = fans.stream().filter(f -> "局扇同停".equals(f.fanKindName())).mapToInt(FanDualStopFact::count).sum();
        int pairMain = fans.stream().filter(f -> "主扇同停".equals(f.fanKindName())).mapToInt(FanDualStopFact::count).sum();

        return new FactsPacket(all.reportDate(), all.generatedAt(),
                alarm, prevAlarm, (alarm + prevAlarm) / 2,
                fault, fault, fault, ch4, co,
                gas, ms, surge, anoms, List.of(), "按授权矿井范围汇总。",
                pairLocal, pairMain, fans);
    }
}

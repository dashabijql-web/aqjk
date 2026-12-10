package com.xkjt.aqjk.screen;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.xkjt.aqjk.config.AqjkProperties.LocalFan;
import com.xkjt.aqjk.config.AqjkProperties.Rules;

/**
 * 测点分类（现场特例都在 application.yml 的 aqjk.rules，见改版计划"4 件数据口径"和"新加一个小板块"）。
 * 只按矿上填的类型和安装位置分，不看读数。
 */
public final class SensorRules {

    private final Set<String> methane;
    private final Map<String, List<String>> methaneByMine;
    private final Set<String> co;
    private final List<String> pipeWords;
    private final Set<String> o2;
    private final Set<String> temp;
    private final List<String> tempExclude;
    private final Set<String> localFanTypes;
    private final Set<String> mainFanTypes;
    private final LocalFan localFan;
    private final List<String> onoffExclude;
    private final int onlineWindowMinutes;
    private final int mineOfflineMinutes;

    public SensorRules(Rules r) {
        this.methane = Set.copyOf(r.methaneTypes());
        this.methaneByMine = Map.copyOf(r.methaneTypesByMine());
        this.co = Set.copyOf(r.coTypes());
        this.pipeWords = List.copyOf(r.pipeExcludeWords());
        this.o2 = Set.copyOf(r.o2Types());
        this.temp = Set.copyOf(r.tempTypes());
        this.tempExclude = List.copyOf(r.tempExcludeWords());
        this.localFanTypes = Set.copyOf(r.localFanTypes());
        this.mainFanTypes = Set.copyOf(r.mainFanTypes());
        this.localFan = r.localFan();
        this.onoffExclude = List.copyOf(r.onoffExcludeWords());
        this.onlineWindowMinutes = r.onlineWindowMinutes();
        this.mineOfflineMinutes = r.mineOfflineMinutes();
    }

    public int onlineWindowMinutes() {
        return onlineWindowMinutes;
    }

    public int mineOfflineMinutes() {
        return mineOfflineMinutes;
    }

    /** 这个矿把这个类型当甲烷（含玉华的 0044）。不看安装位置。 */
    public boolean isMethaneType(String mine, String type) {
        if (type == null) return false;
        if (methane.contains(type)) return true;
        List<String> extra = methaneByMine.get(mine);
        return extra != null && extra.contains(type);
    }

    public boolean isCoType(String type) {
        return type != null && co.contains(type);
    }

    /** 甲烷或 CO 类型（5 分钟统计只留这些测点；管道的到算曲线时再按安装位置去掉）。 */
    public boolean isGasType(String mine, String type) {
        return isMethaneType(mine, type) || isCoType(type);
    }

    /** 这几个矿算甲烷、CO 的全部类型（5 分钟统计只取这些测点）。 */
    public List<String> gasTypes(java.util.Collection<String> mines) {
        java.util.TreeSet<String> out = new java.util.TreeSet<>(methane);
        out.addAll(co);
        for (String m : mines) out.addAll(methaneByMine.getOrDefault(m, List.of()));
        return List.copyOf(out);
    }

    /** 安装位置带"管道、管路、埋管"：抽采管道里的，不算井下环境。 */
    public boolean isPipe(String address) {
        return containsAny(address, pipeWords);
    }

    /** 井下环境的甲烷 / CO（算最高值、曲线、CO 超限次数用）；别的类型是 null。 */
    public SensorKind envGas(String mine, String type, String address) {
        if (isPipe(address)) return null;
        if (isMethaneType(mine, type)) return SensorKind.CH4;
        if (isCoType(type)) return SensorKind.CO;
        return null;
    }

    /** 传感器在线板块归哪一类；7 类都不是就是 null。 */
    public SensorKind kindOf(String mine, String type, String address) {
        if (type == null) return null;
        SensorKind gas = envGas(mine, type, address);
        if (gas != null) return gas;
        if (isGasType(mine, type)) return null; // 管道里的甲烷 / CO
        if (o2.contains(type)) return SensorKind.O2;
        if (temp.contains(type)) return isPipe(address) || containsAny(address, tempExclude) ? null : SensorKind.TEMP;
        if (localFanTypes.contains(type)) return SensorKind.FAN_LOCAL;
        if (mainFanTypes.contains(type)) return SensorKind.FAN_MAIN;
        if (localFan != null && type.equals(localFan.sensorType())) {
            if (containsAny(address, localFan.includeWords()) && !containsAny(address, localFan.excludeWords()))
                return SensorKind.FAN_LOCAL;
            return containsAny(address, onoffExclude) ? null : SensorKind.ONOFF;
        }
        return null;
    }

    private static boolean containsAny(String s, List<String> words) {
        if (s == null || words == null) return false;
        for (String w : words) if (!w.isEmpty() && s.contains(w)) return true;
        return false;
    }
}

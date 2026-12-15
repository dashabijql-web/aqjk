package com.xkjt.aqjk.screen;

import java.util.HashMap;
import java.util.Map;

/**
 * 传感器类型的名字、单位、开关量报警时的文字（页面上报警卡、浮框、语音用）。
 * 照《煤安监办〔2019〕42号 附件2》附录 B.2 表 B-2（原文在 docs/协议/），
 * <b>不用库里的字典表 SYS_DICT</b>（从 0038 起错了一位）。名字用页面上的简称（和 web/src/mock/screen.js 的 SENSOR 一致：
 * 环境瓦斯 0001、高低浓瓦斯 0011、激光甲烷 0043 都叫"甲烷"，风筒状态叫"风筒"）；演示数据里没有的照标准的描述。
 *
 * <p>单位只在报警表的单位是空的时候补：只写三个库里实际出现过的（12-11 只读查有效测点），其余空着、不猜。
 * 开关量有两种文字：{@link #stateText} 是读数 0 / 1（电源状态还有 2）各表示什么，照表 B-2 的备注，进行中的报警用它；
 * {@link #alarmText} 是"报警时的那个状态"（局扇停、风门开、风筒无风……），已结束的报警没有读数，用它。
 * <b>不用测点自己的 ON_DES / OFF_DES</b>：接入细则的补充（docs/协议/ 那份 .doc）要求"开描述、停描述按国家字典，
 * 不可随意修改 0、1 状态意义"；12-11 查到陕甘库里一个不展示的矿（620823009200）有 5 个风门、14 个烟雾描述写反了，
 * 读数却和正常的一样按国家字典走（平时都是 0），说明以国家字典为准更可靠（11 个展示的矿里没有写反的）。
 */
public final class SensorTypes {

    /** states：读数 0、1、2… 各表示什么（表 B-2 备注）；模拟量是空的。 */
    private record T(String name, String unit, String alarmText, String... states) {}

    private static final Map<String, T> TYPES = new HashMap<>();

    private static void put(String code, String name, String unit) {
        TYPES.put(code, new T(name, unit, null));
    }

    private static void sw(String code, String name, String alarmText, String... states) {
        TYPES.put(code, new T(name, "", alarmText, states));
    }

    static {
        // ---- 模拟量 ----
        put("0001", "甲烷", "%CH4"); // 环境瓦斯
        put("0002", "风速", "m/s");
        put("0003", "温度", "℃"); // 环境温度
        put("0004", "一氧化碳", "ppm");
        put("0005", "风压", "kPa");
        put("0006", "负压", "kPa");
        put("0007", "水池水位", "m");
        put("0008", "煤位", "");
        put("0009", "硫化氢", "");
        put("0010", "水温度", "");
        put("0011", "甲烷", "%CH4"); // 高低浓瓦斯
        put("0012", "氧气", "%");
        put("0013", "二氧化碳", "%");
        put("0014", "粉尘", "mg/m³");
        put("0015", "电压", "V");
        put("0016", "频率", "");
        put("0017", "电流", "A");
        put("0018", "湿度", "%RH");
        put("0019", "风量", "m³/min");
        put("0020", "顶板离层位移", "");
        put("0021", "坝体位移", "");
        put("0022", "管道甲烷", "%CH4"); // 管道瓦斯
        put("0023", "管道温度", "℃");
        put("0024", "水质", "");
        put("0025", "管道压力", "kPa");
        put("0026", "轴承温度", "℃");
        put("0027", "噪音", "");
        put("0028", "电机温度", "");
        put("0029", "水库水位", "");
        put("0030", "浸润线", "");
        put("0031", "降雨量", "");
        put("0032", "液压压力", "");
        put("0033", "围岩应力", "");
        put("0034", "钻孔应力", "");
        put("0035", "锚杆应力", "");
        put("0036", "混合瓦斯流量", "m³/min");
        put("0037", "纯瓦斯流量", "m³/min");
        put("0038", "管道一氧化碳", "ppm");
        put("0039", "氢气", "%");
        put("0040", "管道流量", "m³/min");
        put("0041", "二氧化氮", "");
        put("0042", "二氧化硫", "");
        put("0043", "甲烷", "%CH4"); // 激光甲烷
        put("0044", "氨气", ""); // 托管库玉华把激光甲烷填成了 0044：按矿的规则算成甲烷时名字另给（见 name）
        put("0045", "氮气", "");
        put("0046", "乙烯", "");
        put("0047", "乙烷", "");
        put("0048", "压强", "");
        put("0049", "液位", "m");
        put("0050", "物位", "");
        put("0051", "开度", "");
        put("0052", "高度", "");
        put("0053", "流量", "");
        // ---- 开关量（标准里写了 0 / 1 各表示什么；报警文字取"出事的那一边"）----
        sw("1001", "局部通风机", "停", "停", "开");
        sw("1002", "风门", "开", "关", "开");
        sw("1003", "风筒", "无风", "无风", "有风"); // 风筒状态
        sw("1004", "设备开停", "停", "停", "开");
        sw("1005", "开关", null, "关", "开");
        sw("1006", "风向", "逆风", "逆风", "顺风");
        sw("1007", "煤仓空满", null, "空仓", "满仓");
        sw("1008", "烟雾", "有烟雾", "无烟雾", "有烟雾");
        sw("1009", "断电器", "断电", "断电", "复电");
        sw("1010", "主通风机", "停", "停", "开");
        sw("1011", "馈电器", "无电", "无电", "有电"); // 负荷侧无电压 / 有电压
        sw("1012", "声光报警器", "报警", "无报警", "报警");
        sw("1013", "计量开停控制器", "停", "停止", "开启");
        sw("1014", "控制量", null, "断开", "合并");
        sw("1015", "馈电", null, "关", "开");
        // ---- 累计量 ----
        put("3001", "产量", "");
        put("3002", "瓦斯抽放量", "m³");
        put("3003", "排水量", "");
        put("3004", "钩数", "");
        put("3005", "水流量", "");
        // ---- 分站、电源 ----
        sw("4001", "分站", "故障", "故障", "正常");
        sw("4002", "电源状态", "直流供电", "无电", "交流供电", "直流供电");
    }

    private SensorTypes() {}

    /** 页面上的名字。井下环境甲烷测点（含玉华的 0044）一律"甲烷"、CO 测点"一氧化碳"；标准里没有的类型叫"测点"。 */
    public static String name(String type, SensorKind gas) {
        if (gas == SensorKind.CH4) return "甲烷";
        if (gas == SensorKind.CO) return "一氧化碳";
        T t = type == null ? null : TYPES.get(type);
        return t == null ? "测点" : t.name();
    }

    /**
     * 报警表单位是空的时候补：井下环境甲烷 / CO 测点按气体补 %CH4 / ppm（玉华的激光甲烷填成了 0044，按类型补不出来，第十二轮 #7），
     * 别的按类型补；补不出来是 ""（页面拼字时不会出现 "null"）。
     */
    public static String unit(String fromDb, String type, SensorKind gas) {
        if (fromDb != null && !fromDb.isBlank()) return fromDb.trim();
        if (gas == SensorKind.CH4) return "%CH4";
        if (gas == SensorKind.CO) return "ppm";
        T t = type == null ? null : TYPES.get(type);
        return t == null ? "" : t.unit();
    }

    /** 开关量（类型 1、4 开头）报警时那个状态的文字；模拟量、标准里没写的是 null。 */
    public static String alarmText(String type) {
        T t = type == null ? null : TYPES.get(type);
        return t == null ? null : t.alarmText();
    }

    /** 开关量读数（SENSOR_VALUE_OTHER，"0" / "1" / "2"）按标准表示什么；模拟量、标准里没写的、读数认不出的是 null。 */
    public static String stateText(String type, String reading) {
        T t = type == null ? null : TYPES.get(type);
        if (t == null || reading == null || t.states().length == 0) return null;
        try {
            int i = Integer.parseInt(reading.trim());
            return i >= 0 && i < t.states().length ? t.states()[i] : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 模拟量：类型 0 开头（还有 3 开头的累计量）。开关量、分站是 1、4 开头。 */
    public static boolean analog(String type) {
        return type != null && (type.startsWith("0") || type.startsWith("3"));
    }

    /**
     * 报警/故障显示名：开关量的 001 报警优先用国家标准真实报警状态词（如风门“开”、风筒“无风”、局扇“停”），
     * 不再笼统写成“超限”；4002 电源状态仍保留“供电异常”。
     */
    public static String eventTypeName(String alarmType, String sensorType) {
        if (Codes.T_OVER.equals(alarmType) && !analog(sensorType)
                && (sensorType == null || !Codes.FAULT_SENSOR_TYPES.contains(sensorType))) {
            String text = alarmText(sensorType);
            if (text != null && !text.isBlank()) return text;
        }
        return Codes.typeName(alarmType, sensorType);
    }

    /** 按事件对象取显示名：局扇/主扇同停直接标“局扇同停”“主扇同停”，其余走 {@link #eventTypeName(String, String)}。 */
    public static String eventTypeName(AlarmEvent e) {
        if (e.isPairLocal()) return "局扇同停";
        if (e.isPairMain()) return "主扇同停";
        return eventTypeName(e.type(), e.sensorType());
    }
}

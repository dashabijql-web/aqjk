package com.xkjt.aqjk.screen;

/**
 * 接入标准里的几个编码（《煤安监办〔2019〕42号 附件2》，和 v1.13 一样）。
 * 库里的字典表 SYS_DICT 从 0038 起错了一位，不用它。
 */
public final class Codes {

    private Codes() {}

    // ---- B.4 测点状态（SENSOR_INFO.SENSOR_STATUS10 是这 8 位二进制转成的十进制）----
    public static final int ST_OVER = 1;           // 超限报警
    public static final int ST_CUTOFF = 2;         // 断电
    public static final int ST_CALIBRATE = 4;      // 标校
    public static final int ST_OVER_RANGE = 8;     // 超量程
    public static final int ST_STATION_FAULT = 16; // 分站故障
    public static final int ST_NO_PATROL = 32;     // 不巡检
    public static final int ST_PAUSED = 64;        // 暂停
    public static final int ST_SENSOR_FAULT = 128; // 传感器故障（断线时就是它）
    /** 这几位有一位是 1，读数就不是真实情况（分站故障、不巡检、暂停、传感器故障）：不算"有数据"，也不算进最高值 */
    public static final int ST_NOT_REAL = ST_STATION_FAULT | ST_NO_PATROL | ST_PAUSED | ST_SENSOR_FAULT;

    // ---- B.3 报警 / 异常类型（SENSOR_ALARM.EXCEPTION_TYPE、SENSOR_INFO.WARN_STATUS）----
    public static final String T_OVER = "001";        // 超限
    public static final String T_CUTOFF = "002";      // 断电
    public static final String T_FEED = "003";        // 馈电异常
    public static final String T_BREAK = "004";       // 断线
    public static final String T_STATION_POWER = "005"; // 基站断电
    public static final String T_STATION_DOWN = "006";  // 基站不通
    public static final String T_CALIBRATE = "007";   // 标校
    public static final String T_OVER_RANGE = "008";  // 超量程
    public static final String T_WARN_HIGH = "009";   // 超上限预警
    public static final String T_WARN_LOW = "010";    // 超下限预警

    /** 报警类型分几档（和 web/src/config/dict.js 的 level 一致）。 */
    public enum Level {
        /** 超限、断电、馈电异常："今日报警"只算这一档 */
        ALARM,
        /** 断线、基站断电、基站不通、超量程："设备故障" */
        FAULT,
        /** 标校：不算、不显示 */
        INFO,
        /** 预警（矿上不报，近 30 天 0 条） */
        WARN,
        /** 标准里没有的编码 */
        OTHER
    }

    /** 报警类型的名字（B.3；和 web/src/config/dict.js 的 ALARM_TYPES 一致）。标准里没有的原样返回编码。 */
    public static String typeName(String type) {
        if (type == null) return "";
        return switch (type) {
            case T_OVER -> "超限";
            case T_CUTOFF -> "断电";
            case T_FEED -> "馈电异常";
            case T_BREAK -> "断线";
            case T_STATION_POWER -> "基站断电";
            case T_STATION_DOWN -> "基站不通";
            case T_CALIBRATE -> "标校";
            case T_OVER_RANGE -> "超量程";
            case T_WARN_HIGH -> "超上限预警";
            case T_WARN_LOW -> "超下限预警";
            default -> type;
        };
    }

    /**
     * 这几种测点报"超限、断电、馈电异常"时不算报警、算故障（用户 12-11 定）：
     * 分站电源 4002 报超限就是"直流供电"（分站断了市电、用电池撑着）——是设备供电的事，不是安全报警。
     * 12-11 查库：近 30 天只有玉华这么报，结束了的 491 条、中位 2.3 分钟；当天早上 32 个分站一起转直流，一家占了今日报警的一半多。
     * 算故障：橙色、进"故障"数，不进当前报警、今日报警，不出报警时刻、不响
     */
    public static final java.util.Set<String> FAULT_SENSOR_TYPES = java.util.Set.of("4002");

    /** 按报警类型和测点类型分档：FAULT_SENSOR_TYPES 里的测点，报警档的一律算故障 */
    public static Level level(String type, String sensorType) {
        Level lv = level(type);
        return lv == Level.ALARM && sensorType != null && FAULT_SENSOR_TYPES.contains(sensorType) ? Level.FAULT : lv;
    }

    /** 名字：FAULT_SENSOR_TYPES 里的测点报警档的写"供电异常"（不写"超限"，免得看成报警） */
    public static String typeName(String type, String sensorType) {
        if (level(type) == Level.ALARM && sensorType != null && FAULT_SENSOR_TYPES.contains(sensorType)) return "供电异常";
        if (T_OVER.equals(type) && sensorType != null) {
            String state = SensorTypes.alarmText(sensorType);
            if (state != null) return state;
        }
        return typeName(type);
    }

    public static Level level(String type) {
        if (type == null) return Level.OTHER;
        return switch (type) {
            case T_OVER, T_CUTOFF, T_FEED -> Level.ALARM;
            case T_BREAK, T_STATION_POWER, T_STATION_DOWN, T_OVER_RANGE -> Level.FAULT;
            case T_CALIBRATE -> Level.INFO;
            case T_WARN_HIGH, T_WARN_LOW -> Level.WARN;
            default -> Level.OTHER;
        };
    }

    /**
     * 测点编码里的传感器类型：编码是"矿井编码 12 位 + 系统 2 位 + MN/KG + 类型 4 位 + …"，第 17～20 位就是类型
     * （12-10 查过三个库的有效测点，全部和 SENSOR_TYPE 对得上）。报警表、统计表没有类型列，实时表里查不到这个测点时用它。
     */
    public static String typeFromCode(String sensorCode) {
        if (sensorCode == null || sensorCode.length() < 20) return null;
        String t = sensorCode.substring(16, 20);
        for (int i = 0; i < 4; i++) if (!Character.isDigit(t.charAt(i))) return null;
        return t;
    }
}

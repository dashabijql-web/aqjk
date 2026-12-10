package com.xkjt.aqjk.screen;

/** 传感器在线板块的 7 类（顺序就是页面上的顺序，key 和 web/src/mock/screen.js 的 KINDS 一致）。 */
public enum SensorKind {
    CH4("ch4", "甲烷"),
    CO("co", "一氧化碳"),
    O2("o2", "氧气"),
    TEMP("temp", "温度"),
    FAN_LOCAL("fanLocal", "局部通风机"),
    FAN_MAIN("fanMain", "主通风机"),
    ONOFF("onoff", "设备开停");

    public final String key;
    public final String label;

    SensorKind(String key, String label) {
        this.key = key;
        this.label = label;
    }
}

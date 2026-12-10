package com.xkjt.aqjk.config;

import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * application.yml 里 aqjk.* 的全部配置。默认值在 jar 里的 application.yml，
 * 128.4 上服务目录的 config/application.yml 会盖掉同名项（库的连接只写在那里）。
 *
 * @param handoffMd 只在 Mac 开发时用：项目交接 md 的路径，库的连接从里面那张表读
 * @param dbs       三个库：xj 新疆库、sg 陕甘库、tg 托管库
 * @param mines     展示的矿
 * @param rules     现场特例和口径
 * @param regions   页面上的片区（顺序就是页面上的顺序，和 web/src/config/mines.js 的 REGIONS 一致）
 */
@ConfigurationProperties("aqjk")
public record AqjkProperties(
        String handoffMd,
        Map<String, Db> dbs,
        List<Mine> mines,
        Rules rules,
        @DefaultValue List<Region> regions) {

    /**
     * @param key       xj / sg / xz / tg（矿的 region 写的就是它）
     * @param name      全称，如"新疆片区"
     * @param shortName 简称，如"新疆"（传感器在线板块用）
     */
    public record Region(String key, String name, String shortName) {}

    /**
     * 一个库的连接。url / username / password 只在仓库外的配置里写。
     *
     * @param handoffRow 开发时用：交接 md 里这个库那一行的第一格
     * @param schema     表的主人（解析程序的账号，如 XJLW）。不写就当和登录账号一样；用单独的只读账号登录时必须写
     */
    public record Db(String name, String url, String username, String password, String handoffRow, String schema) {
        @Override
        public String toString() { // 别让密码进日志
            return "Db[name=" + name + ", url=" + url + ", username=" + username + ", password=***]";
        }
    }

    /**
     * @param code     12 位矿井编码
     * @param region   页面上归哪个片区（xj / sg / xz / tg）
     * @param db       数据在哪个库（xj / sg / tg），和 region 不一定相同
     * @param fullName 全名（巡视卡、地图悬停框上用；和 web/src/config/mines.js 一致）
     */
    public record Mine(String code, String name, String region, String db, String fullName) {}

    /**
     * @param methaneTypes        算甲烷最高值的传感器类型
     * @param methaneTypesByMine  个别矿额外算作甲烷的类型（矿编码 → 类型），玉华的 0044
     * @param coTypes             算 CO 最高值的传感器类型
     * @param pipeExcludeWords    安装位置带这些词的不算环境测点
     * @param localFan            哪些设备开停算局部通风机
     * @param onlineWindowMinutes 多久没数据算不在线
     * @param o2Types             传感器在线板块"氧气"的类型
     * @param tempTypes           "温度"的类型（环境温度）
     * @param tempExcludeWords    温度里安装位置带这些词的不算（量的是设备，不是巷道环境）
     * @param localFanTypes       "局部通风机"的类型（另有 1004 里按安装位置归进来的，见 localFan）
     * @param mainFanTypes        "主通风机"的类型
     * @param onoffExcludeWords   设备开停（localFan.sensorType 里不算局扇的）安装位置带这些词的不算（馈电、风筒、调试）
     * @param mineOfflineMinutes  矿多久没上传文件（MINE_INFO.LAST_TIME_SERVER）算离线
     */
    public record Rules(
            List<String> methaneTypes,
            @DefaultValue Map<String, List<String>> methaneTypesByMine,
            List<String> coTypes,
            List<String> pipeExcludeWords,
            LocalFan localFan,
            @DefaultValue("30") int onlineWindowMinutes,
            @DefaultValue("0012") List<String> o2Types,
            @DefaultValue("0003") List<String> tempTypes,
            @DefaultValue List<String> tempExcludeWords,
            @DefaultValue("1001") List<String> localFanTypes,
            @DefaultValue("1010") List<String> mainFanTypes,
            @DefaultValue List<String> onoffExcludeWords,
            @DefaultValue("10") int mineOfflineMinutes) {}

    /** 设备开停里，安装位置带 includeWords 之一、又不带 excludeWords 的，算局部通风机。 */
    public record LocalFan(String sensorType, List<String> includeWords, @DefaultValue List<String> excludeWords) {}
}

package com.xkjt.aqjk.auth;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 登录相关的数值（application.yml 的 aqjk.auth.*）。默认值就是第八轮评审定的，一般不用改；
 * 本机开发测空闲超时时可以在 dev 配置里把 idle-timeout 调短。
 *
 * @param dbFile               本机 SQLite 文件（相对服务目录）
 * @param idleTimeout          多久没动鼠标键盘就退出（GET /api/screen 这类轮询不算"在用"）
 * @param rememberMeDays       记住我：连续这么多天没用才失效（每用一次续上）
 * @param rememberMeGraceSeconds 记住我令牌刚换过的这几秒内旧令牌还认
 * @param lockTries            同一账号在同一台电脑上连续输错几次锁定
 * @param lockMinutes          锁多久
 * @param globalLockTries      同一账号 lockMinutes 分钟内在所有电脑上合计输错几次，整个账号锁定
 * @param passwordMaxAgeDays   个人账号多少天必须改密（通用账号不强制）
 * @param passwordHistory      新密码不能和最近几次的一样
 * @param statusCacheSeconds   账号停用、改密后最多多少秒踢下线（账号状态在内存里缓存这么久）
 * @param touchSeconds         前端有操作时最多多久报一次"在用"
 * @param secureCookie         Cookie 只走 HTTPS（A8 上 HTTPS 后改 true）
 * @param backupKeepDays       SQLite 每日备份留几天
 */
@ConfigurationProperties("aqjk.auth")
public record AuthProperties(
        @DefaultValue("data/aqjk.db") String dbFile,
        @DefaultValue("30m") Duration idleTimeout,
        @DefaultValue("7") int rememberMeDays,
        @DefaultValue("15") int rememberMeGraceSeconds,
        @DefaultValue("5") int lockTries,
        @DefaultValue("15") int lockMinutes,
        @DefaultValue("20") int globalLockTries,
        @DefaultValue("90") int passwordMaxAgeDays,
        @DefaultValue("3") int passwordHistory,
        @DefaultValue("10") int statusCacheSeconds,
        @DefaultValue("300") int touchSeconds,
        @DefaultValue("false") boolean secureCookie,
        @DefaultValue("30") int backupKeepDays) {
}

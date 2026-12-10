package com.xkjt.aqjk.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class PasswordsTest {

    @Test
    void 规则() {
        assertThat(Passwords.check("Ab3$kQ9!mZ2w", "zhang", List.of())).isEmpty();
        assertThat(Passwords.check("short1A!", "u", List.of())).anyMatch(s -> s.contains("长度"));
        assertThat(Passwords.check("alllowercase", "u", List.of())).anyMatch(s -> s.contains("3 类"));
        assertThat(Passwords.check("Zhang-2026-Ok", "zhang", List.of())).anyMatch(s -> s.contains("账号名"));
        assertThat(Passwords.check("Xkjt@20261210", "u", List.of())).anyMatch(s -> s.contains("常见"));
        assertThat(Passwords.check("P@ssw0rd123!", "u", List.of())).anyMatch(s -> s.contains("常见"));
        String h = Passwords.hash("Ab3$kQ9!mZ2w");
        assertThat(h).startsWith("{bcrypt}$2a$12$");
        assertThat(Passwords.check("Ab3$kQ9!mZ2w", "u", List.of(h))).anyMatch(s -> s.contains("最近用过"));
        assertThat(Passwords.check("汉字密码汉字密码汉字密码汉字密码汉字密码汉字密码汉字密码Aa1", "u", List.of())).anyMatch(s -> s.contains("字节"));
    }

    @Test
    void 比对和随机() {
        String h = Passwords.hash("Ab3$kQ9!mZ2w");
        assertThat(Passwords.matches("Ab3$kQ9!mZ2w", h)).isTrue();
        assertThat(Passwords.matches("wrong", h)).isFalse();
        assertThat(Passwords.matches("anything", null)).as("账号不存在").isFalse();
        assertThat(Passwords.matches("x".repeat(100), h)).as("超长不比").isFalse();
        for (int i = 0; i < 20; i++) {
            String p = Passwords.random(14, "xkjt");
            assertThat(p).hasSize(14).doesNotContain("0", "O", "1", "l", "I", "'", "\"", "\\", "`");
            assertThat(Passwords.check(p, "xkjt", List.of())).isEmpty();
        }
    }
}

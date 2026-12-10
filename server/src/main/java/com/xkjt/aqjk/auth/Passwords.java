package com.xkjt.aqjk.auth;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * 密码：哈希、规则、随机生成（第八轮第 5、6 题）。服务和命令行共用。
 * <ul>
 * <li>存 {@code {bcrypt}$2a$12$...}（强度 12）；以后换算法时旧哈希照样认</li>
 * <li>规则：10～64 位（UTF-8 不超过 72 字节，bcrypt 只看前 72 字节）；大写、小写、数字、符号 4 类里至少 3 类
 *     （空格、控制字符不算符号）；不能含控制字符；开头结尾不能是空格（容易输错）；
 *     不能含账号名；不能是常见弱口令（含 xkjt、xukuang、admin 这类变体）；不能和最近 3 次一样</li>
 * <li>随机密码 14 位，4 类都有，去掉容易看错的 0 O 1 l I 和命令行里麻烦的引号、反斜杠</li>
 * </ul>
 */
public final class Passwords {

    private Passwords() {}

    public static final int MIN = 10, MAX = 64, MAX_BYTES = 72;

    private static final PasswordEncoder ENCODER = new DelegatingPasswordEncoder("bcrypt",
            Map.of("bcrypt", new BCryptPasswordEncoder(12)));

    /** 账号不存在时也算一次 bcrypt，耗时和存在的账号一样（猜不出哪些账号存在）。 */
    private static final String DUMMY = ENCODER.encode("aqjk-dummy-" + System.nanoTime());

    public static PasswordEncoder encoder() { return ENCODER; }

    public static String hash(String raw) {
        if (tooLong(raw)) throw new IllegalArgumentException("密码超过 " + MAX_BYTES + " 字节");
        return ENCODER.encode(raw);
    }

    /** 比对密码；hash 为 null（账号不存在）时拿假哈希算一遍再返回 false。超长的不比、直接 false（也算一遍）。 */
    public static boolean matches(String raw, String hash) {
        if (raw == null) raw = "";
        boolean bad = tooLong(raw) || hash == null;
        boolean ok = ENCODER.matches(bad ? "x" : raw, bad ? DUMMY : hash);
        return ok && !bad;
    }

    private static boolean tooLong(String raw) {
        return raw.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES;
    }

    // 常见弱口令（小写比较）。再加上"含这些词"的一律不行
    private static final Set<String> WEAK = Set.of(
            "1234567890", "12345678910", "123456789a", "a123456789", "1q2w3e4r5t", "1qaz2wsx3edc", "1qaz@wsx3edc",
            "qwertyuiop", "qwerty12345", "asdfghjkl;", "zxcvbnm123", "abcd123456", "abc1234567", "aa12345678",
            "password1!", "password123", "passw0rd!", "p@ssw0rd123", "p@ssword123", "iloveyou12", "welcome123",
            "admin12345", "admin@1234", "admin@123456", "administrator", "root123456", "test123456", "user123456",
            "1111111111", "0000000000", "8888888888", "6666666666", "1234512345", "1122334455", "5201314520",
            "woaini1314", "a1b2c3d4e5", "q1w2e3r4t5", "zaq12wsxcde", "!qaz2wsx3edc", "1qaz!qaz", "qazwsxedc123");
    private static final List<String> WEAK_PARTS = List.of(
            "xkjt", "xukuang", "xuzhou", "xzkj", "aqjk", "anquan", "jiankong", "admin", "password", "passw0rd",
            "p@ssw0rd", "p@ssword", "qwerty", "123456", "654321", "abcdef", "111111", "888888", "666666", "000000");

    /**
     * 最低限度的检查（命令行 --weak 跳过规则时也要过）：不能是空的、不超过 72 字节、不含控制字符、首尾不是空格。
     * 只给通用账号用（用户 12-10 定：xkjt 的密码设成好记的，别的账号照规则）。
     */
    public static List<String> basic(String raw) {
        List<String> bad = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            bad.add("不能是空的");
            return bad;
        }
        if (tooLong(raw)) bad.add("太长（不能超过 " + MAX_BYTES + " 字节）");
        if (raw.chars().anyMatch(Character::isISOControl)) bad.add("不能含控制字符（换行、制表符等）");
        if (isSpace(raw.codePointAt(0)) || isSpace(raw.codePointBefore(raw.length()))) bad.add("开头和结尾不能是空格");
        return bad;
    }

    /** 检查新密码，返回不合格的原因（空 = 合格）。history 是最近几次的哈希（含当前的）。 */
    public static List<String> check(String raw, String username, List<String> history) {
        List<String> bad = new ArrayList<>();
        if (raw == null) raw = "";
        int len = raw.codePointCount(0, raw.length());
        if (len < MIN || len > MAX) bad.add("长度要 " + MIN + "～" + MAX + " 位");
        if (tooLong(raw)) bad.add("太长（不能超过 " + MAX_BYTES + " 字节，一个汉字占 3 字节）");
        int kinds = 0;
        if (raw.chars().anyMatch(Character::isUpperCase)) kinds++;
        if (raw.chars().anyMatch(Character::isLowerCase)) kinds++;
        if (raw.chars().anyMatch(Character::isDigit)) kinds++;
        if (raw.chars().anyMatch(Passwords::isSymbol)) kinds++;
        if (kinds < 3) bad.add("大写字母、小写字母、数字、符号 4 类里至少要有 3 类（空格不算符号）");
        if (raw.chars().anyMatch(Character::isISOControl)) bad.add("不能含控制字符（换行、制表符等）");
        if (!raw.isEmpty() && (isSpace(raw.codePointAt(0)) || isSpace(raw.codePointBefore(raw.length()))))
            bad.add("开头和结尾不能是空格");
        String low = raw.toLowerCase(Locale.ROOT);
        String user = UserRepo.normalize(username);
        if (!user.isEmpty() && low.contains(user)) bad.add("不能含账号名");
        if (WEAK.contains(low) || WEAK_PARTS.stream().anyMatch(low::contains)) bad.add("太常见、容易被猜到");
        if (bad.isEmpty() && history != null) {
            for (String h : history) {
                if (h != null && !h.isBlank() && ENCODER.matches(raw, h)) {
                    bad.add("不能和最近用过的密码一样");
                    break;
                }
            }
        }
        return bad;
    }

    /** 符号：看得见的、不是字母数字的（空格、控制字符不算）。 */
    private static boolean isSymbol(int c) {
        return !Character.isLetterOrDigit(c) && !isSpace(c) && !Character.isISOControl(c);
    }

    private static boolean isSpace(int c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static final String UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String LOWER = "abcdefghijkmnopqrstuvwxyz";
    private static final String DIGIT = "23456789";
    private static final String SYMBOL = "!@#$%^&*-_=+?";
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 随机密码（4 类都有，且一定过得了 check）。 */
    public static String random(int length, String username) {
        String all = UPPER + LOWER + DIGIT + SYMBOL;
        while (true) {
            List<Character> cs = new ArrayList<>();
            cs.add(pick(UPPER));
            cs.add(pick(LOWER));
            cs.add(pick(DIGIT));
            cs.add(pick(SYMBOL));
            while (cs.size() < length) cs.add(pick(all));
            Collections.shuffle(cs, RANDOM);
            StringBuilder sb = new StringBuilder();
            cs.forEach(sb::append);
            String p = sb.toString();
            if (check(p, username, List.of()).isEmpty()) return p;
        }
    }

    private static char pick(String s) {
        return s.charAt(RANDOM.nextInt(s.length()));
    }
}

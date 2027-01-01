package com.ft.radsurvival.core;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minecraft 服务端版本号（纯 Java，无 Bukkit 依赖，便于单测）。
 *
 * <p><b>为什么需要一个专门的类型</b>：Minecraft 从 2026 年起改用<b>年份式版本号</b>
 * （{@code 26.1} / {@code 26.2} / {@code 26.3}），与旧的 {@code 1.21.x} 并列存在，
 * 字符串比较会直接出错（{@code "26.3" < "1.21.8"} 在字典序下为真——因为 '2' < '1' 不成立，
 * 实际字典序 "1..." &lt; "2..."，但 {@code "26.10" < "26.9"} 又会错）。因此必须按
 * <b>数值三段</b>比较。</p>
 *
 * <p><b>解析口径</b>：只取开头的 {@code 主.次.修订} 数字段，忽略后面的一切
 * （{@code -R0.1-SNAPSHOT}、{@code -rc-3}、{@code -snapshot-10} 等）。
 * 这正好对应 {@code Bukkit.getMinecraftVersion()} 与 {@code Bukkit.getBukkitVersion()}
 * 两种来源的差异：前者给 {@code 1.21.8}，后者给 {@code 1.21.8-R0.1-SNAPSHOT}。</p>
 *
 * <p><b>不可解析时返回 {@code null}</b>（不抛异常）：版本号是外部输入，
 * 任何「猜一个默认值」都可能让插件在错误的服务端上假装兼容。</p>
 */
public final class MinecraftVersion implements Comparable<MinecraftVersion> {

    /** 只匹配开头的主/次/修订号，其余全部忽略。 */
    private static final Pattern LEADING = Pattern.compile("^\\s*(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?");

    private final int major;
    private final int minor;
    private final int patch;
    /** 原始字符串（日志/`/rad status` 用；可为 null 表示无输入）。 */
    private final String raw;

    private MinecraftVersion(int major, int minor, int patch, String raw) {
        this.major = major;
        this.minor = minor;
        this.patch = patch;
        this.raw = raw;
    }

    public static MinecraftVersion of(int major, int minor, int patch) {
        return new MinecraftVersion(major, minor, patch, null);
    }

    /**
     * 解析版本字符串。
     *
     * @param text 形如 {@code 1.21.8} / {@code 1.21.8-R0.1-SNAPSHOT} / {@code 26.3} / {@code 26.3-rc-3}
     * @return 版本对象；无数字前缀或为 null 时返回 {@code null}
     */
    public static MinecraftVersion parse(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = LEADING.matcher(text);
        if (!m.find()) {
            return null;
        }
        int major = Integer.parseInt(m.group(1));
        int minor = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
        int patch = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
        return new MinecraftVersion(major, minor, patch, text.trim());
    }

    public int major() {
        return major;
    }

    public int minor() {
        return minor;
    }

    public int patch() {
        return patch;
    }

    /** 原始输入（未 trim 前的调用方字符串原样保留；{@link #of} 构造时为 null）。 */
    public String raw() {
        return raw;
    }

    /** 主版本是否已进入年份式编号（26.x+）。仅用于展示口径，不参与支持判定。 */
    public boolean calendarScheme() {
        return major >= 26;
    }

    @Override
    public int compareTo(MinecraftVersion other) {
        int c = Integer.compare(major, other.major);
        if (c != 0) {
            return c;
        }
        c = Integer.compare(minor, other.minor);
        if (c != 0) {
            return c;
        }
        return Integer.compare(patch, other.patch);
    }

    public boolean isAtLeast(MinecraftVersion other) {
        return compareTo(other) >= 0;
    }

    public boolean isBefore(MinecraftVersion other) {
        return compareTo(other) < 0;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof MinecraftVersion other)) {
            return false;
        }
        return major == other.major && minor == other.minor && patch == other.patch;
    }

    @Override
    public int hashCode() {
        return Objects.hash(major, minor, patch);
    }

    /** 规范短名：{@code 1.21.8} / {@code 26.3}（修订为 0 时省略）。 */
    @Override
    public String toString() {
        if (patch == 0) {
            return major + "." + minor;
        }
        return major + "." + minor + "." + patch;
    }

    /** 日志用：有原始串时附上，便于管理员核对服务端自报的版本。 */
    public String describe() {
        return raw == null || raw.equals(toString()) ? toString() : toString() + "（raw=" + raw + "）";
    }
}
package com.ft.radsurvival.core;

/**
 * 受支持的 Minecraft 服务端版本区间（纯 Java，无 Bukkit 依赖，便于单测）。
 *
 * <p><b>区间口径（v1.7）</b>：{@code 1.21.11} ~ {@code 26.4.1}，两端都含。依据：</p>
 * <ul>
 *   <li><b>下端 1.21.11</b>：本插件的编译基线（{@code pom.xml} 的 {@code paper.api.version}）。
 *       按最低端 API 编译是「一份 jar 跑整段区间」的唯一可靠做法——反向（按 26.3 编译）
 *       会引用 1.21.11 之后才有的成员，在低端服务端上直接 {@code NoSuchMethodError}；
 *       而且 26.x 的 API 类是 Java 25 class 文件，{@code --release 21} 根本读不了。</li>
 *   <li><b>上端 26.4.1</b>：真机冒烟通过（Paper 26.4.1-94 与 26.4-71），见 ACCEPTANCE §P。
 *       再往后的版本未实测，故上端只作为「已实测边界」，越界<b>不拒绝、只告警</b>。</li>
 * </ul>
 *
 * <p><b>为什么越界不硬拒</b>：Minecraft 的补丁版本对 Bukkit API 的破坏通常是「删/改个别成员」，
 * 而本插件只用稳定的 Bukkit + 少量 Paper API。真删了成员时，JVM 会在<b>调用点</b>抛
 * {@code NoSuchMethodError} 并带完整栈——那比一句「版本不支持」更有诊断价值。
 * 反过来，硬拒会让「26.5 其实完全能用」变成一次误杀。拒绝只留给<b>已知不可运行</b>的
 * 服务端形态（Folia / 纯 Spigot，见 {@link ServerBrand}）。</p>
 *
 * <p><b>与 {@code plugin.yml} 的 {@code api-version} 的分工</b>：</p>
 * <ul>
 *   <li>下端由 {@code api-version: '1.21.11'} 在<b>加载阶段</b>由服务端自己拦（英文提示
 *       "requires a newer version"）。这是唯一能真正生效的下端防线——插件类都还没加载，
 *       我们的中文提示不可能输出（Folia 死代码教训，DEVELOPMENT §10.8.1）。</li>
 *   <li>本类只负责<b>可运行时的自述</b>：把「服务端自报版本 vs 支持区间」打进启动日志，
 *       越界时给一条 WARNING。它<b>不重复承担</b>下端拒绝职责，因此也不存在「写了但跑不到」
 *       的死分支。</li>
 * </ul>
 */
public final class ServerVersionSupport {

    /** 支持区间下端（含）：编译基线的版本。 */
    public static final MinecraftVersion MIN = MinecraftVersion.of(1, 21, 11);

    /** 支持区间上端（含）：最后一个真机实测通过的版本。 */
    public static final MinecraftVersion MAX = MinecraftVersion.of(26, 4, 1);

    /** 版本所处位置。 */
    public enum Band {
        /** 低于已在真机验证过的下端（正常情况下由 {@code api-version} 在加载期拦掉）。 */
        BELOW_MIN("低于已验证下限"),
        /** 区间内：已在真机验证。 */
        TESTED("已验证区间内"),
        /** 高于区间上端：未实测，继续运行但告警。 */
        ABOVE_MAX("高于已验证上限（未实测）"),
        /** 版本号无法解析：不判定，继续运行。 */
        UNKNOWN("版本号不可解析");

        private final String displayName;

        Band(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    /** 判定结果。 */
    public record Assessment(MinecraftVersion version, Band band) {

        /** 单行摘要：{@code 服务端 1.21.11 · 支持区间 1.21.11–26.4.1 · 已验证区间内}。 */
        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append("服务端 ").append(version == null ? "未知" : version.describe());
            sb.append(" · 支持区间 ").append(rangeText());
            sb.append(" · ").append(band.displayName());
            return sb.toString();
        }

        /**
         * 需要 WARNING 的说明；不需要时为 null（区间内 / 无法解析都不告警）。
         *
         * <p>高于上端时给出「仍会运行 + 请附日志反馈」的口径，而不是「不支持」——
         * 见类注释的理由。</p>
         */
        public String warning() {
            if (band == Band.ABOVE_MAX) {
                return "服务端版本 " + version + " 高于本插件已验证的上限 " + MAX
                        + "，将按已验证行为继续运行；如遇异常请附上本行与完整栈反馈。";
            }
            return null;
        }
    }

    private ServerVersionSupport() {
    }

    /** 支持区间的可读文本：{@code 1.21.11–26.4.1}。 */
    public static String rangeText() {
        return MIN + "–" + MAX;
    }

    /**
     * 判定服务端版本。
     *
     * @param version {@link MinecraftVersion#parse} 的结果；null 表示无法解析
     */
    public static Assessment assess(MinecraftVersion version) {
        if (version == null) {
            return new Assessment(null, Band.UNKNOWN);
        }
        if (version.isBefore(MIN)) {
            return new Assessment(version, Band.BELOW_MIN);
        }
        if (version.compareTo(MAX) > 0) {
            return new Assessment(version, Band.ABOVE_MAX);
        }
        return new Assessment(version, Band.TESTED);
    }

    /**
     * 便捷入口：直接把服务端自报的字符串交给本方法。
     *
     * @param minecraftVersion {@code Bukkit.getMinecraftVersion()} 的返回值
     */
    public static Assessment assess(String minecraftVersion) {
        return assess(MinecraftVersion.parse(minecraftVersion));
    }
}
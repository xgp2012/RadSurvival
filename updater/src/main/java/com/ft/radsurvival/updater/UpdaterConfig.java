package com.ft.radsurvival.updater;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 更新器配置：一个<b>扁平</b>的 {@code key: value} 文件（{@code config.yml}）。
 *
 * <p><b>为什么不用 YAML 库</b>：本项目的更新器要在「服务端可能已经半坏」的场景下工作，
 * 自身依赖越少越好。它需要的配置只有 7 个标量键，没有任何嵌套——为此再 shade 一个
 * SnakeYAML（约 300 KB）不划算，而手写一个<b>只认扁平标量</b>的解析器只有几十行，
 * 且边界（注释、引号、空值、未知键）都能被单测钉死。</p>
 *
 * <p><b>明确的取舍</b>：不支持嵌套、不支持列表、不支持多行字符串。写错了不会被静默忽略——
 * 解析器对「没见过的键」和「不是 {@code key: value} 的行」都会记一条 warning 并跳过，
 * 由 {@link #warnings()} 交给调用方打印。静默吞掉配置错误是最难排查的一类问题。</p>
 */
public final class UpdaterConfig {

    /** GitHub 仓库（{@code owner/repo}）。 */
    private final String repo;

    /** 是否启用自动检查（关掉后只剩 {@code /radupdate} 手动命令）。 */
    private final boolean enabled;

    /** 检查间隔（小时），≤0 表示只在启用时检查一次、不做周期任务。 */
    private final int checkIntervalHours;

    /** 是否要求并校验 {@code .sha256} 资产；关掉只影响「能不能发现半截文件」。 */
    private final boolean requireChecksum;

    /** 装到 {@code plugins/} 下的文件名（固定名，保证同一时刻只有一份本体）。 */
    private final String targetJarName;

    /** 本体插件名，用于校验下载到的 jar 确实是它。 */
    private final String expectedPluginName;

    /** 可选：GitHub token（未认证 60 次/小时，认证后 5000 次/小时）。 */
    private final String githubToken;

    /** 解析期发现的问题（未知键、无法识别的行），由调用方打印。 */
    private final List<String> warnings;

    private UpdaterConfig(String repo, boolean enabled, int checkIntervalHours, boolean requireChecksum,
                          String targetJarName, String expectedPluginName, String githubToken,
                          List<String> warnings) {
        this.repo = repo;
        this.enabled = enabled;
        this.checkIntervalHours = checkIntervalHours;
        this.requireChecksum = requireChecksum;
        this.targetJarName = targetJarName;
        this.expectedPluginName = expectedPluginName;
        this.githubToken = githubToken;
        this.warnings = List.copyOf(warnings);
    }

    /** 默认值即「开箱可用」，全部键都可以不写。 */
    public static UpdaterConfig defaults() {
        return new UpdaterConfig("xgp2012/RadSurvival", true, 6, true,
                "RadSurvival.jar", "RadSurvival", "", List.of());
    }

    /**
     * 解析扁平 {@code key: value} 文本。非法行与未知键记 warning 后跳过，
     * 已识别的键照常生效——一个坏键不该让整个更新器停摆。
     */
    public static UpdaterConfig parse(String text) {
        UpdaterConfig base = defaults();
        List<String> warnings = new ArrayList<>();
        Map<String, String> values = new LinkedHashMap<>();

        for (String rawLine : text.split("\\R")) {
            String line = stripComment(rawLine).trim();
            if (line.isEmpty()) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                warnings.add("无法识别的配置行（已跳过）：" + rawLine.trim());
                continue;
            }
            String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = unquote(line.substring(colon + 1).trim());
            values.put(key, value);
        }

        String repo = textOrDefault(values, "repo", base.repo(), warnings);
        boolean enabled = boolOrDefault(values, "enabled", base.enabled(), warnings);
        String token = textOrDefault(values, "github-token", base.githubToken(), warnings, false);
        String targetJar = textOrDefault(values, "target-jar", base.targetJarName(), warnings);
        String expected = textOrDefault(values, "expected-plugin-name", base.expectedPluginName(), warnings);
        int interval = intOrDefault(values, "check-interval-hours", base.checkIntervalHours(), warnings);
        boolean checksum = boolOrDefault(values, "require-checksum", base.requireChecksum(), warnings);

        for (String key : values.keySet()) {
            if (!KNOWN_KEYS.contains(key)) {
                warnings.add("未知配置键（已忽略）：" + key);
            }
        }

        if (interval < 0) {
            warnings.add("check-interval-hours 不能为负，已按 0 处理（只在启用时检查一次）");
            interval = 0;
        }
        // 这两个值会拼进文件路径，必须挡住目录穿越与空值
        targetJar = safeFileName(targetJar, warnings);

        return new UpdaterConfig(repo, enabled, interval, checksum, targetJar, expected, token, warnings);
    }

    private static final java.util.Set<String> KNOWN_KEYS = java.util.Set.of(
            "enabled", "repo", "check-interval-hours", "require-checksum",
            "target-jar", "expected-plugin-name", "github-token");

    /** 去掉行内注释，但不破坏引号里的 {@code #}。 */
    private static String stripComment(String line) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == '#' && !inSingle && !inDouble) {
                // 只有「行首或前面是空白」的 # 才算注释，避免把 URL 里的 # 当注释
                if (i == 0 || Character.isWhitespace(line.charAt(i - 1))) {
                    return line.substring(0, i);
                }
            }
        }
        return line;
    }

    private static String unquote(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    private static String textOrDefault(Map<String, String> values, String key,
                                        String fallback, List<String> warnings) {
        return textOrDefault(values, key, fallback, warnings, true);
    }

    /**
     * @param warnIfBlank 显式留空时是否要提示。{@code github-token} 用 false：
     *                    「留空 = 不配置」是它的正常用法，不该每次启动都警告一句。
     */
    private static String textOrDefault(Map<String, String> values, String key, String fallback,
                                        List<String> warnings, boolean warnIfBlank) {
        if (!values.containsKey(key)) {
            return fallback;
        }
        String value = values.get(key);
        if (value.isBlank()) {
            if (warnIfBlank) {
                warnings.add(key + " 为空，已回退默认值 " + fallback);
            }
            return fallback;
        }
        return value;
    }

    private static int intOrDefault(Map<String, String> values, String key,
                                    int fallback, List<String> warnings) {
        String raw = values.get(key);
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            warnings.add(key + " 不是整数（" + raw + "），已回退默认值 " + fallback);
            return fallback;
        }
    }

    private static boolean boolOrDefault(Map<String, String> values, String key,
                                         boolean fallback, List<String> warnings) {
        String raw = values.get(key);
        if (raw == null) {
            return fallback;
        }
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if (v.equals("true") || v.equals("yes") || v.equals("on")) {
            return true;
        }
        if (v.equals("false") || v.equals("no") || v.equals("off")) {
            return false;
        }
        warnings.add(key + " 不是布尔值（" + raw + "），已回退默认值 " + fallback);
        return fallback;
    }

    /** 目标文件名必须是一个纯文件名：挡掉 {@code ../}、绝对路径与空值。 */
    private static String safeFileName(String name, List<String> warnings) {
        String fallback = "RadSurvival.jar";
        if (name.isBlank()) {
            warnings.add("target-jar 为空，已回退 " + fallback);
            return fallback;
        }
        if (name.contains("/") || name.contains("\\") || name.contains("..")) {
            warnings.add("target-jar 不能含路径分隔符或 ..（" + name + "），已回退 " + fallback);
            return fallback;
        }
        if (!name.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            warnings.add("target-jar 应以 .jar 结尾（" + name + "），已回退 " + fallback);
            return fallback;
        }
        return name;
    }

    /** 渲染回默认配置文件（首次生成时用，带注释）。 */
    public static String defaultFileContent() {
        return """
                # RadSurvival 更新器配置（扁平 key: value，不支持嵌套）
                #
                # 这个插件唯一的职责：把 RadSurvival 本体下载/更新到 plugins/ 下。
                # 你只需要装这一个 jar，本体不用手动下载，也不用手动替换。

                # 是否启用自动检查。改成 false 只保留 /radupdate 手动命令。
                enabled: true

                # GitHub 仓库（owner/repo）
                repo: xgp2012/RadSurvival

                # 自动检查间隔（小时）。0 = 只在服务器启动时检查一次。
                # 未认证的 GitHub API 限额是 60 次/小时，按 IP 计；本更新器会带 ETag 做条件请求，
                # 没新版本时几乎不消耗额度，所以 6 小时是很安全的默认值。
                check-interval-hours: 6

                # 是否校验 .sha256 资产。强烈建议保持 true：
                # 它能发现「下载被代理截断」这类半截文件，否则坏 jar 会被当成好 jar 装进去。
                require-checksum: true

                # 装到 plugins/ 下的文件名。必须是固定名——
                # 如果按版本号命名，plugins/ 里会累积多个 jar，服务端会重复加载同一个插件。
                target-jar: RadSurvival.jar

                # 下载到的 jar 里 plugin.yml 的 name 必须是这个值，否则拒绝安装。
                # 这是为了防止仓库被改名/资产被替换时装进一个不相干的东西。
                expected-plugin-name: RadSurvival

                # 可选：GitHub 个人访问令牌（只读公开仓库即可，无需任何 scope）。
                # 填了以后限额从 60 次/小时升到 5000 次/小时，适合一次开很多台服的服主。
                github-token: ''
                """;
    }

    public String repo() {
        return repo;
    }

    /** 自动检查是否启用。 */
    public boolean enabled() {
        return enabled;
    }

    public int checkIntervalHours() {
        return checkIntervalHours;
    }

    public boolean requireChecksum() {
        return requireChecksum;
    }

    public String targetJarName() {
        return targetJarName;
    }

    public String expectedPluginName() {
        return expectedPluginName;
    }

    public String githubToken() {
        return githubToken;
    }

    public List<String> warnings() {
        return warnings;
    }

    /** 是否配置了 token（只暴露布尔，避免把 token 打进日志）。 */
    public boolean hasToken() {
        return githubToken != null && !githubToken.isBlank();
    }
}

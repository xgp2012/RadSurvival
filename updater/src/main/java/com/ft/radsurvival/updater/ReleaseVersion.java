package com.ft.radsurvival.updater;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 发布版本号的解析与比较（纯 Java，可单测）。
 *
 * <p><b>为什么单独写一个</b>：CI 的发布名是 {@code RadSurvival-2026-10-25-3}，
 * 也就是「日期 + 当天第几次构建」。这种编号<b>不能按字符串比</b>：
 * {@code 2026-10-25-10} 字典序小于 {@code 2026-10-25-3}，但它是更新的版本。
 * 一旦比错，更新器会得出「已是最新」而永远不升级——静默失效，比报错难查得多。</p>
 *
 * <p>同时兼容语义化版本（{@code 1.6.0} / {@code v1.6.0}）：手动发的版本号也能比。</p>
 */
public final class ReleaseVersion implements Comparable<ReleaseVersion> {

    /** {@code 2026-10-25-3}（允许带 RadSurvival- 前缀）。 */
    private static final Pattern DATE_BUILD =
            Pattern.compile("^(?:radsurvival-)?(\\d{4})-(\\d{2})-(\\d{2})-(\\d+)$",
                    Pattern.CASE_INSENSITIVE);

    /** {@code 1.6.0} / {@code v1.6.0} / {@code 1.6}（允许后缀如 -beta）。 */
    private static final Pattern SEMVER =
            Pattern.compile("^v?(\\d+)\\.(\\d+)(?:\\.(\\d+))?(?:[-+].*)?$",
                    Pattern.CASE_INSENSITIVE);

    private final String raw;

    /** 归一化后的比较键：逐段数值比较，段数不同时补 0。 */
    private final List<Integer> parts;

    private ReleaseVersion(String raw, List<Integer> parts) {
        this.raw = raw;
        this.parts = List.copyOf(parts);
    }

    /**
     * 解析版本号。
     *
     * @return 无法识别时返回 {@code null}（例如 "latest"、空串），调用方需显式处理
     */
    public static ReleaseVersion parse(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }

        Matcher dateBuild = DATE_BUILD.matcher(trimmed);
        if (dateBuild.matches()) {
            // 日期当三段年份/月/日，第 4 段是当天构建号。
            // raw 归一化成「去掉 RadSurvival- 前缀与 .jar 后缀」的干净版本串——
            // 它会出现在日志、/radupdate 输出和状态文件里，带前缀只会让人困惑；
            // 构建号也归一化掉前导零（03 → 3），避免同一个版本出现两种写法。
            int year = Integer.parseInt(dateBuild.group(1));
            int month = Integer.parseInt(dateBuild.group(2));
            int day = Integer.parseInt(dateBuild.group(3));
            int build = Integer.parseInt(dateBuild.group(4));
            String canonical = String.format(java.util.Locale.ROOT, "%04d-%02d-%02d-%d", year, month, day, build);
            return new ReleaseVersion(canonical, List.of(year, month, day, build));
        }

        Matcher semver = SEMVER.matcher(trimmed);
        if (semver.matches()) {
            List<Integer> parts = new ArrayList<>(3);
            parts.add(Integer.parseInt(semver.group(1)));
            parts.add(semver.group(2) == null ? 0 : Integer.parseInt(semver.group(2)));
            parts.add(semver.group(3) == null ? 0 : Integer.parseInt(semver.group(3)));
            return new ReleaseVersion(trimmed, parts);
        }
        return null;
    }

    /**
     * 从发布资产的 jar 文件名里取版本：{@code RadSurvival-2026-10-25-3.jar} → {@code 2026-10-25-3}。
     *
     * @return 不符合命名规则时返回 {@code null}
     */
    public static ReleaseVersion fromAssetName(String assetName) {
        if (assetName == null || !assetName.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            return null;
        }
        return parse(assetName.substring(0, assetName.length() - ".jar".length()));
    }

    @Override
    public int compareTo(ReleaseVersion other) {
        int max = Math.max(parts.size(), other.parts.size());
        for (int i = 0; i < max; i++) {
            int left = i < parts.size() ? parts.get(i) : 0;
            int right = i < other.parts.size() ? other.parts.get(i) : 0;
            if (left != right) {
                return Integer.compare(left, right);
            }
        }
        return 0;
    }

    /** 日期式编号（{@code 2026-10-25-3}）与语义化编号（{@code 1.6.0}）不能直接比大小。 */
    public boolean sameScheme(ReleaseVersion other) {
        return parts.size() == other.parts.size();
    }

    public String raw() {
        return raw;
    }

    @Override
    public String toString() {
        return raw;
    }

    @Override
    public boolean equals(Object o) {
        // 只比 parts：1.6 与 1.6.0 是同一个版本，不能因为写法不同就判不等
        return o instanceof ReleaseVersion other && parts.equals(other.parts);
    }

    @Override
    public int hashCode() {
        return parts.hashCode();
    }
}

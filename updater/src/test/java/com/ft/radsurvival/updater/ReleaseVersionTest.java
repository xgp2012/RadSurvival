package com.ft.radsurvival.updater;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link ReleaseVersion} 的比较规则。
 *
 * <p><b>为什么要单独测</b>：发布号是「日期 + 当天第几次构建」。按字符串比会得出
 * {@code 2026-12-31-10 < 2026-12-31-3}——更新器于是认为「已是最新」、永远不升级。
 * 这是「静默不工作」，比报错难查得多，所以这里把边界逐条钉死。</p>
 */
class ReleaseVersionTest {

    @Test
    @DisplayName("同一天：构建号按数值比，10 > 9 > 3")
    void sameDayBuildNumber() {
        assertThat(ReleaseVersion.parse("2026-12-31-10"))
                .isGreaterThan(ReleaseVersion.parse("2026-12-31-9"));
        assertThat(ReleaseVersion.parse("2026-12-31-10"))
                .isGreaterThan(ReleaseVersion.parse("2026-12-31-3"));
        assertThat(ReleaseVersion.parse("2026-12-31-3"))
                .isGreaterThan(ReleaseVersion.parse("2026-12-31-2"));
    }

    @Test
    @DisplayName("跨天 / 跨月 / 跨年都按日期递增")
    void dateProgression() {
        assertThat(ReleaseVersion.parse("2026-12-31-1"))
                .isGreaterThan(ReleaseVersion.parse("2026-12-30-99"));
        assertThat(ReleaseVersion.parse("2027-01-01-1"))
                .isGreaterThan(ReleaseVersion.parse("2026-12-31-1"));
        assertThat(ReleaseVersion.parse("2026-11-01-1"))
                .isGreaterThan(ReleaseVersion.parse("2026-10-31-9"));
    }

    @Test
    @DisplayName("带 RadSurvival- 前缀和 .jar 后缀都能解析")
    void prefixesAndSuffixes() {
        assertThat(ReleaseVersion.fromAssetName("RadSurvival-2026-12-31-2.jar"))
                .isEqualTo(ReleaseVersion.parse("2026-12-31-2"));
        assertThat(ReleaseVersion.parse("RadSurvival-2026-12-31-2"))
                .isEqualTo(ReleaseVersion.parse("2026-12-31-2"));
        // 大小写不敏感
        assertThat(ReleaseVersion.parse("radsurvival-2026-12-31-2"))
                .isEqualTo(ReleaseVersion.parse("2026-12-31-2"));
    }

    @Test
    @DisplayName("语义化版本也能比（1.6.0 / v1.7.0 / 1.6）")
    void semver() {
        assertThat(ReleaseVersion.parse("v1.7.0")).isGreaterThan(ReleaseVersion.parse("1.6.0"));
        assertThat(ReleaseVersion.parse("1.6")).isEqualTo(ReleaseVersion.parse("1.6.0"));
        assertThat(ReleaseVersion.parse("1.10.0")).isGreaterThan(ReleaseVersion.parse("1.9.9"));
    }

    @Test
    @DisplayName("两种编号规则不互相比较（sameScheme 为 false）")
    void differentSchemes() {
        ReleaseVersion date = ReleaseVersion.parse("2026-12-31-2");
        ReleaseVersion semver = ReleaseVersion.parse("1.7.0");

        assertThat(date.sameScheme(semver)).isFalse();
        assertThat(date.sameScheme(ReleaseVersion.parse("2026-12-30-1"))).isTrue();
        // 它们确实会「比出大小」，但调用方必须先判 sameScheme 再用，
        // 否则 2026 > 1 会让日期式版本永远压住语义化版本
        assertThat(date).isGreaterThan(semver);
    }

    @Test
    @DisplayName("无法解析的输入返回 null，绝不猜")
    void unparseable() {
        assertThat(ReleaseVersion.parse(null)).isNull();
        assertThat(ReleaseVersion.parse("")).isNull();
        assertThat(ReleaseVersion.parse("latest")).isNull();
        assertThat(ReleaseVersion.parse("2026-12")).isNull();
        assertThat(ReleaseVersion.fromAssetName("RadSurvival-sources.jar")).isNull();
        assertThat(ReleaseVersion.fromAssetName("RadSurvival-2026-12-31-2.jar.sha256")).isNull();
        assertThat(ReleaseVersion.fromAssetName(null)).isNull();
    }

    @Test
    @DisplayName("相等性与 hashCode 一致（便于去重/比较状态）")
    void equality() {
        ReleaseVersion a = ReleaseVersion.parse("2026-12-31-2");
        ReleaseVersion b = ReleaseVersion.parse("RadSurvival-2026-12-31-2");
        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(a.raw()).isEqualTo("2026-12-31-2");
    }
}

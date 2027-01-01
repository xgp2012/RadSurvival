package com.ft.radsurvival.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@link MinecraftVersion} 与 {@link ServerVersionSupport} 的单元测试（v1.5 支持区间）。
 *
 * <p><b>为什么这些用例值钱</b>：Minecraft 从 2026 年起同时存在两套版本号
 * （{@code 1.21.8} 与 {@code 26.3}），任何一处用字符串比较都会把「26.3 &lt; 1.21.8」
 * 判成真/假中的一边。区间判定错一次的后果是全服管理员看到错误的「支持/不支持」提示，
 * 而不是一次崩溃——这类「说错了但不崩」的缺陷最难被发现，所以这里逐段钉住数值语义。</p>
 */
class MinecraftVersionTest {

    @Nested
    @DisplayName("解析：只取开头的 主.次.修订，忽略后缀")
    class Parsing {

        @Test
        @DisplayName("旧编号：1.21.8（getMinecraftVersion 口径）")
        void legacyPlain() {
            MinecraftVersion v = MinecraftVersion.parse("1.21.8");

            assertThat(v).isNotNull();
            assertThat(v.major()).isEqualTo(1);
            assertThat(v.minor()).isEqualTo(21);
            assertThat(v.patch()).isEqualTo(8);
            assertThat(v.toString()).isEqualTo("1.21.8");
            assertThat(v.calendarScheme()).isFalse();
        }

        @Test
        @DisplayName("旧编号带后缀：1.21.8-R0.1-SNAPSHOT（getBukkitVersion 口径）")
        void legacyWithSuffix() {
            MinecraftVersion v = MinecraftVersion.parse("1.21.8-R0.1-SNAPSHOT");

            assertThat(v).isEqualTo(MinecraftVersion.of(1, 21, 8));
            assertThat(v.raw()).isEqualTo("1.21.8-R0.1-SNAPSHOT");
            assertThat(v.describe()).contains("raw=1.21.8-R0.1-SNAPSHOT");
        }

        @Test
        @DisplayName("年份式编号：26.3 / 26.3-rc-3 / 26.4-snapshot-10")
        void calendarScheme() {
            assertThat(MinecraftVersion.parse("26.3")).isEqualTo(MinecraftVersion.of(26, 3, 0));
            assertThat(MinecraftVersion.parse("26.3-rc-3")).isEqualTo(MinecraftVersion.of(26, 3, 0));
            assertThat(MinecraftVersion.parse("26.4-snapshot-10")).isEqualTo(MinecraftVersion.of(26, 4, 0));
            assertThat(MinecraftVersion.parse("26.3").calendarScheme()).isTrue();
        }

        @Test
        @DisplayName("缺修订号按 0 补齐：1.21 → 1.21.0；26.1 → 26.1.0")
        void missingPatchIsZero() {
            assertThat(MinecraftVersion.parse("1.21")).isEqualTo(MinecraftVersion.of(1, 21, 0));
            assertThat(MinecraftVersion.parse("26.1")).isEqualTo(MinecraftVersion.of(26, 1, 0));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"   ", "Paper", "unknown", "-R0.1-SNAPSHOT"})
        @DisplayName("不可解析一律返回 null（不猜默认值，避免假装兼容）")
        void unparseableReturnsNull(String text) {
            assertThat(MinecraftVersion.parse(text)).isNull();
        }
    }

    @Nested
    @DisplayName("比较：数值三段，不是字符串字典序")
    class Ordering {

        @ParameterizedTest
        @CsvSource({
                // 同一主版本内
                "1.21.8,  1.21.11, -1",
                "1.21.11, 1.21.8,   1",
                "1.21.8,  1.21.8,   0",
                // 跨代（字符串比较会在这里出错：'2' > '1' 但语义要让 26 更大——两边一致；
                //  真正会翻车的是 1.21.9 vs 1.21.11 的字典序，上面已钉住）
                "1.21.8,  26.3,   -1",
                "26.3,    1.21.8,   1",
                // 年份式内部：26.10 > 26.9（字典序会判反）
                "26.10,   26.9,     1",
                "26.9,    26.10,   -1",
                // 修订号参与比较
                "26.1.1,  26.1.2,  -1"
        })
        @DisplayName("按 主 → 次 → 修订 数值比较")
        void numericOrder(String left, String right, int expectedSign) {
            assertThat(Integer.signum(MinecraftVersion.parse(left).compareTo(MinecraftVersion.parse(right))))
                    .isEqualTo(expectedSign);
        }

        @Test
        @DisplayName("isAtLeast / isBefore 与 compareTo 同源")
        void helpersAgreeWithCompareTo() {
            MinecraftVersion floor = MinecraftVersion.of(1, 21, 8);

            assertThat(MinecraftVersion.parse("1.21.8").isAtLeast(floor)).isTrue();
            assertThat(MinecraftVersion.parse("1.21.7").isAtLeast(floor)).isFalse();
            assertThat(MinecraftVersion.parse("1.21.7").isBefore(floor)).isTrue();
            assertThat(MinecraftVersion.parse("26.3").isAtLeast(floor)).isTrue();
        }
    }

    @Nested
    @DisplayName("支持区间判定：1.21.11 – 26.4.1，两端都含")
    class Assessment {

        @Test
        @DisplayName("区间常量本身：MIN=1.21.11，MAX=26.4.1，文本 1.21.11–26.4.1")
        void constants() {
            assertThat(ServerVersionSupport.MIN).isEqualTo(MinecraftVersion.of(1, 21, 11));
            assertThat(ServerVersionSupport.MAX).isEqualTo(MinecraftVersion.of(26, 4, 1));
            assertThat(ServerVersionSupport.rangeText()).isEqualTo("1.21.11–26.4.1");
        }

        @ParameterizedTest
        @ValueSource(strings = {"1.21.11", "1.21.11-R0.1-SNAPSHOT", "1.21.12", "26.1.2", "26.2", "26.3", "26.4", "26.4.1"})
        @DisplayName("区间内（含两端）→ TESTED，且不产生告警")
        void testedBand(String version) {
            ServerVersionSupport.Assessment a = ServerVersionSupport.assess(version);

            assertThat(a.band()).isEqualTo(ServerVersionSupport.Band.TESTED);
            assertThat(a.warning()).isNull();
            assertThat(a.describe()).contains("支持区间 1.21.11–26.4.1").contains("已验证区间内");
        }

        @ParameterizedTest
        @ValueSource(strings = {"1.21.8", "1.21.10", "1.21.4", "1.20.6", "1.13"})
        @DisplayName("低于下端 → BELOW_MIN（正常由 api-version 在加载期拦掉，这里只判定）")
        void belowMin(String version) {
            ServerVersionSupport.Assessment a = ServerVersionSupport.assess(version);

            assertThat(a.band()).isEqualTo(ServerVersionSupport.Band.BELOW_MIN);
            // 低于下限不再额外告警：服务端根本加载不到这里（api-version 已拦）
            assertThat(a.warning()).isNull();
        }

        @ParameterizedTest
        @ValueSource(strings = {"26.4.2", "26.5", "26.10", "27.1"})
        @DisplayName("高于上端 → ABOVE_MAX，带一条「仍会运行、请附日志」的 WARNING（不拒绝）")
        void aboveMax(String version) {
            ServerVersionSupport.Assessment a = ServerVersionSupport.assess(version);

            assertThat(a.band()).isEqualTo(ServerVersionSupport.Band.ABOVE_MAX);
            assertThat(a.warning())
                    .isNotNull()
                    .contains("高于本插件已验证的上限 26.4.1")
                    .contains("继续运行");
        }

        @Test
        @DisplayName("版本号不可解析 → UNKNOWN，不判定也不告警（绝不猜）")
        void unknown() {
            ServerVersionSupport.Assessment a = ServerVersionSupport.assess("MockBukkit");

            assertThat(a.band()).isEqualTo(ServerVersionSupport.Band.UNKNOWN);
            assertThat(a.version()).isNull();
            assertThat(a.warning()).isNull();
            assertThat(a.describe()).contains("服务端 未知");
        }
    }
}
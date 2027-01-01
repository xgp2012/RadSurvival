package com.ft.radsurvival.placeholder;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import com.ft.radsurvival.RadSurvivalPlugin;

/**
 * {@link RadSurvivalExpansion} 的单元测试（v1.6 PAPI 兼容加固）。
 *
 * <p><b>为什么这类测试以前不存在</b>：expansion 继承 PAPI 的 {@code PlaceholderExpansion}，
 * 而 PAPI 是 provided 依赖——过去没人确认它到底在不在测试类路径上，于是「占位符解析」
 * 一直只能上线肉眼看。Maven 的 provided = compile + test，它本来就在（只是不进产物），
 * 所以这里可以<b>直接对着真实 PAPI 基类</b>验证：标识符、版本、persist、每个占位符的取值、
 * 以及「未知参数返回 null」这条 PAPI 约定。</p>
 *
 * <p>这些用例的价值在漂移检测：PAPI 改了抽象方法签名、或我们把 {@code onRequest} 的
 * null 处理写崩，构建期就会红——而不是等服主的计分板显示空白。</p>
 */
class RadSurvivalExpansionTest {

    private ServerMock server;
    private RadSurvivalPlugin plugin;
    private PlayerMock player;
    private RadSurvivalExpansion expansion;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        plugin = MockBukkit.load(RadSurvivalPlugin.class);
        player = server.addPlayer("Notch");
        expansion = new RadSurvivalExpansion(plugin);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    // ---------------------------------------------------------------- 元数据

    @Test
    @DisplayName("标识符/作者/版本/persist 是 PAPI 注册与重载语义的前提")
    void metadata() {
        assertThat(expansion.getIdentifier()).isEqualTo("radsurvival");
        assertThat(expansion.getAuthor()).isNotBlank();
        assertThat(expansion.getVersion()).isEqualTo(plugin.getDescription().getVersion());
        assertThat(expansion.persist()).as("PAPI 重载后仍需保留").isTrue();
        assertThat(expansion.getRequiredPlugin())
                .as("不声明宿主插件：否则改名/换 fork 会让占位符静默消失")
                .isNull();
    }

    // ---------------------------------------------------------------- 取值

    @Test
    @DisplayName("exposure 返回 0/1；reduction/timemul 保留两位小数")
    void numericPlaceholders() {
        assertThat(expansion.onRequest(player, "exposure")).isIn("0", "1");
        assertThat(expansion.onRequest(player, "reduction")).matches("\\d+\\.\\d{2}");
        assertThat(expansion.onRequest(player, "timemul")).matches("\\d+\\.\\d{2}");
    }

    @Test
    @DisplayName("corrosion 为整数百分比，dust 与 immune 是同一口径的两个名字")
    void corrosionAndImmunity() {
        assertThat(expansion.onRequest(player, "corrosion")).matches("\\d+");
        assertThat(expansion.onRequest(player, "dust")).isEqualTo("0");
        assertThat(expansion.onRequest(player, "immune"))
                .as("别名必须与 dust 完全一致，避免两处各算一遍")
                .isEqualTo(expansion.onRequest(player, "dust"));
    }

    @Test
    @DisplayName("stage 只在达到阈值时升级：none → warn → danger")
    void stageReflectsConfig() {
        var api = plugin.api();
        api.setCorrosion(player, 0.0);
        assertThat(expansion.onRequest(player, "stage")).isEqualTo("none");

        api.setCorrosion(player, 60.0);
        assertThat(expansion.onRequest(player, "stage")).isEqualTo("warn");

        api.setCorrosion(player, 90.0);
        assertThat(expansion.onRequest(player, "stage")).isEqualTo("danger");
    }

    @Test
    @DisplayName("login_pending：没装登录插件时恒为 0（不误报「未登录」）")
    void loginPendingIsZeroWithoutAuthPlugin() {
        assertThat(expansion.onRequest(player, "login_pending")).isEqualTo("0");
    }

    // ---------------------------------------------------------------- 边界

    @Test
    @DisplayName("未知参数返回 null（PAPI 约定：不响应该占位符）")
    void unknownParamReturnsNull() {
        assertThat(expansion.onRequest(player, "nope")).isNull();
        assertThat(expansion.onRequest(player, "corrosion_extra")).isNull();
    }

    @Test
    @DisplayName("params 为 null/空白时不抛 NPE（旧实现会炸，PAPI 只记一条 warning）")
    void blankParamsAreSafe() {
        assertThat(expansion.onRequest(player, null)).isNull();
        assertThat(expansion.onRequest(player, "")).isNull();
        assertThat(expansion.onRequest(player, "   ")).isNull();
    }

    @Test
    @DisplayName("离线/空玩家返回空串（计分板对离线玩家取值的常见形态）")
    void offlinePlayerYieldsEmpty() {
        assertThat(expansion.onRequest(null, "exposure")).isEmpty();
        var offline = server.getOfflinePlayer("Ghost");
        assertThat(expansion.onRequest(offline, "exposure")).isEmpty();
    }

    @Test
    @DisplayName("大小写不敏感：%radsurvival_EXPOSURE% 与 exposure 同值")
    void caseInsensitive() {
        assertThat(expansion.onRequest(player, "EXPOSURE"))
                .isEqualTo(expansion.onRequest(player, "exposure"));
    }
}

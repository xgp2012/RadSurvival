package com.ft.radsurvival.mockbukkit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import com.ft.radsurvival.RadSurvivalPlugin;
import com.ft.radsurvival.core.RadiationTask.RoundOutcome;
import com.ft.radsurvival.core.RadiationTask.RoundResult;

/**
 * 登录宽限门与结算主循环的接线测试（v1.6）。
 *
 * <p><b>为什么单独一个文件</b>：{@code LoginGateTest} 验证的是「门自己的判定」，
 * 但真正会伤到玩家的是<b>主循环有没有听这扇门</b>。这两件事可以各自正确却接错线
 * （例如过滤器插在「已掉血之后」，或读的是另一份配置快照），所以这里跑真实链路：
 * MockBukkit 造一个名为 {@code AuthMe} 的插件让门激活 → 玩家加入 → 单轮结算 → 断言
 * {@code SKIPPED_LOGIN_PENDING} 且零伤害零累积。</p>
 *
 * <p>本测试<b>只走时间宽限分支</b>（MockBukkit 的桩插件没有 AuthMe API），这正好是
 * 「没有公开 API 的登录插件」那条路径——它在真服上最难验证，而覆盖面最大。</p>
 */
class LoginGateSettlementMockBukkitTest {

    private ServerMock server;
    private RadSurvivalPlugin plugin;
    private Support.Fixture fixture;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        // 必须在插件加载前造出来：插件的 onEnable 会立刻探测登录插件并定下「是否激活」
        MockBukkit.createMockPlugin("AuthMe");
        plugin = MockBukkit.load(RadSurvivalPlugin.class);
        fixture = Support.install(plugin, server);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    @DisplayName("装了登录插件时：加入即登记，首轮结算被判定为 SKIPPED_LOGIN_PENDING（零伤害零累积）")
    void pendingPlayerIsSkipped() {
        assertThat(plugin.loginGate()).as("onEnable 应装配登录门").isNotNull();
        assertThat(plugin.loginGate().active()).as("探测到 AuthMe → 门激活").isTrue();

        PlayerMock player = server.addPlayer("Notch"); // addPlayer 会触发 join 事件
        Support.resetCombat(fixture, server);
        fixture.exposed.set(true); // 保证「如果门没生效就一定会掉血」

        RoundOutcome outcome = fixture.task().settleRound(player);

        assertThat(outcome.result()).isEqualTo(RoundResult.SKIPPED_LOGIN_PENDING);
        assertThat(fixture.damages).as("冻结期不得掉血").isEmpty();
        assertThat(fixture.corrosion(player)).as("冻结期不得累积腐蚀").isZero();
        assertThat(player.getHealth()).isEqualTo(20.0);
    }

    @Test
    @DisplayName("宽限到点后恢复结算（门不是永久免疫）：grace-seconds=0 的变体配置下照常掉血")
    void settlementResumesAfterGrace() {
        // 用生产路径模拟「宽限已经过去」：改配置 → reload → 门按新配置重建（grace=0）。
        // 不去反射改门内部的时间戳：那会让被测对象处于测试专属状态。
        Support.applyConfigVariant(plugin, Support.configYamlWith(
                "  grace-seconds: 20", "  grace-seconds: 0"));

        PlayerMock player = server.addPlayer("Notch");
        Support.resetCombat(fixture, server);
        fixture.exposed.set(true);

        RoundOutcome outcome = fixture.task().settleRound(player);

        assertThat(outcome.result()).isNotEqualTo(RoundResult.SKIPPED_LOGIN_PENDING);
        assertThat(fixture.damages).as("宽限结束后必须恢复掉血").hasSize(1);
        assertThat(fixture.corrosion(player)).as("恢复后腐蚀也重新累积").isGreaterThan(0.0);
    }

    @Test
    @DisplayName("没有加入记录的在线玩家（热启用/重载）不被冻结：不臆造宽限窗口")
    void playerWithoutJoinRecordKeepsSettling() {
        PlayerMock late = server.addPlayer("LateJoin");
        plugin.loginGate().onQuit(late); // 抹掉登记，模拟「门装配前就已在线的玩家」

        Support.resetCombat(fixture, server);
        fixture.exposed.set(true);

        assertThat(fixture.task().settleRound(late).result())
                .isNotEqualTo(RoundResult.SKIPPED_LOGIN_PENDING);
        assertThat(fixture.damages).hasSize(1);
    }
}

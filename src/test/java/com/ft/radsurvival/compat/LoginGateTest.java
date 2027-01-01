package com.ft.radsurvival.compat;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import com.ft.radsurvival.config.PluginConfig;

/**
 * {@link LoginGate} 的单元测试（v1.6 登录插件兼容）。
 *
 * <p><b>为什么这些用例必须存在</b>：登录门错两个方向都很难被发现——
 * 判成「已登录」会让玩家在输密码时被晒死；判成「永久未登录」会让该玩家<b>永远免伤</b>，
 * 而表现只是「这个人怎么不掉血」，服主根本不会怀疑到登录插件身上。
 * 因此这里把三条时间线（宽限期 / 上限 / 已登录）逐秒钉死。</p>
 *
 * <p>时钟由 {@link AtomicLong} 注入，不依赖真实时间（不用 sleep，跑得快也不会偶发失败）。</p>
 */
class LoginGateTest {

    private ServerMock server;
    private PlayerMock player;
    private final AtomicLong now = new AtomicLong(1_000_000L);

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        player = server.addPlayer("Notch");
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private static PluginConfig.LoginGateConfig config(int grace, int maxPending) {
        return new PluginConfig.LoginGateConfig(true, PluginConfig.LoginGateConfig.DEFAULT_PLUGINS,
                grace, maxPending);
    }

    /** 假后端：返回固定答案（null = 无法判定）。 */
    private static AuthBackend backend(Boolean answer) {
        return new AuthBackend() {
            @Override
            public String name() {
                return "FakeAuth";
            }

            @Override
            public Boolean isAuthenticated(Player p) {
                return answer;
            }
        };
    }

    // ---------------------------------------------------------------- 未装登录插件

    @Test
    @DisplayName("名单里一个登录插件都没装 → 门不激活，任何玩家都不冻结（不改变原版手感）")
    void inactiveWithoutAuthPlugins() {
        LoginGate gate = new LoginGate(now::get, null, Set.of(), config(20, 300));

        assertThat(gate.active()).isFalse();
        assertThat(gate.describe()).contains("未检测到登录插件");

        gate.onJoin(player);
        assertThat(gate.isPending(player)).isFalse();
        assertThat(gate.pendingCount()).isZero(); // 未激活时不登记，避免无界增长
    }

    // ---------------------------------------------------------------- 只有时间宽限

    @Test
    @DisplayName("无公开 API：只在宽限秒数内冻结，宽限一过立刻开始结算")
    void graceWindowOnly() {
        LoginGate gate = new LoginGate(now::get, null, Set.of("LibreLogin"), config(20, 300));

        assertThat(gate.active()).isTrue();
        gate.onJoin(player);
        assertThat(gate.isPending(player)).as("刚加入：冻结").isTrue();

        now.addAndGet(19_000L);
        assertThat(gate.isPending(player)).as("第 19 秒：仍在宽限内").isTrue();

        now.addAndGet(1_000L);
        assertThat(gate.isPending(player)).as("第 20 秒：宽限到点").isFalse();

        now.addAndGet(600_000L);
        assertThat(gate.isPending(player)).as("之后不再回弹").isFalse();
    }

    @Test
    @DisplayName("宽限 0 秒 = 完全不做时间宽限（服主显式关掉时不得偷偷护住）")
    void zeroGraceMeansNoFreeze() {
        LoginGate gate = new LoginGate(now::get, null, Set.of("LibreLogin"), config(0, 300));

        gate.onJoin(player);
        assertThat(gate.isPending(player)).isFalse();
    }

    // ---------------------------------------------------------------- API 探测

    @Test
    @DisplayName("API 明确「未登录」：全程冻结，且在第 max-pending 秒到点后放行（防永久免疫）")
    void explicitFalseFreezesUntilCap() {
        LoginGate gate = new LoginGate(now::get, backend(Boolean.FALSE), Set.of("AuthMe"), config(20, 300));

        gate.onJoin(player);
        assertThat(gate.isPending(player)).isTrue();

        now.addAndGet(299_000L);
        assertThat(gate.isPending(player)).as("上限前 1 秒仍冻结").isTrue();

        now.addAndGet(1_000L);
        assertThat(gate.isPending(player))
                .as("上限到点必须放行：探测永久为 false 也不能让玩家永久免伤")
                .isFalse();
    }

    @Test
    @DisplayName("API 明确「已登录」：立刻不冻结，且此后不再调用后端（省掉每轮反射）")
    void explicitTrueStopsImmediately() {
        AtomicLong calls = new AtomicLong();
        AuthBackend backend = new AuthBackend() {
            @Override
            public String name() {
                return "FakeAuth";
            }

            @Override
            public Boolean isAuthenticated(Player p) {
                calls.incrementAndGet();
                return Boolean.TRUE;
            }
        };
        LoginGate gate = new LoginGate(now::get, backend, Set.of("AuthMe"), config(20, 300));

        gate.onJoin(player);
        assertThat(gate.isPending(player)).isFalse();

        long afterFirst = calls.get();
        assertThat(gate.isPending(player)).isFalse();
        assertThat(calls.get())
                .as("已登录结论要缓存：否则每个结算周期都做一次反射")
                .isEqualTo(afterFirst);
    }

    @Test
    @DisplayName("API 抛错/返回 null（无法判定）：退回时间宽限，绝不当成已登录")
    void unknownBackendFallsBackToGrace() {
        LoginGate gate = new LoginGate(now::get, backend(null), Set.of("AuthMe"), config(20, 300));

        gate.onJoin(player);
        assertThat(gate.isPending(player)).as("刚加入：宽限内冻结").isTrue();

        now.addAndGet(20_000L);
        assertThat(gate.isPending(player)).as("宽限到点放行").isFalse();
    }

    // ---------------------------------------------------------------- 生命周期

    @Test
    @DisplayName("没有加入记录（插件热启用时的在线玩家）→ 不冻结，也不补登记")
    void noJoinRecordMeansNoFreeze() {
        LoginGate gate = new LoginGate(now::get, backend(Boolean.FALSE), Set.of("AuthMe"), config(20, 300));

        assertThat(gate.isPending(player)).isFalse();
        assertThat(gate.pendingCount()).isZero();
    }

    @Test
    @DisplayName("quit 清登记 / clear 清空：UUID 表不无界增长")
    void quitAndClearDropRecords() {
        LoginGate gate = new LoginGate(now::get, backend(Boolean.FALSE), Set.of("AuthMe"), config(20, 300));

        gate.onJoin(player);
        assertThat(gate.pendingCount()).isEqualTo(1);

        gate.onQuit(player);
        assertThat(gate.pendingCount()).isZero();

        gate.onJoin(player);
        gate.clear();
        assertThat(gate.pendingCount()).isZero();
        assertThat(gate.isPending(player)).isFalse();
    }

    @Test
    @DisplayName("describe() 把「探测到谁 / 有无 API / 宽限与上限」写清楚（日志与 status 同源）")
    void describeTellsTheWholeStory() {
        LoginGate withApi = new LoginGate(now::get, backend(Boolean.TRUE), Set.of("AuthMe", "nLogin"),
                config(20, 300));
        assertThat(withApi.describe())
                .contains("AuthMe, nLogin").contains("探测 FakeAuth")
                .contains("宽限 20s").contains("上限 300s");

        LoginGate noApi = new LoginGate(now::get, null, Set.of("LibreLogin"), config(15, 120));
        assertThat(noApi.describe()).contains("无公开 API").contains("宽限 15s").contains("上限 120s");
    }

    @Test
    @DisplayName("多玩家互不影响：一个待登录不会冻结另一个")
    void perPlayerIsolation() {
        PlayerMock other = server.addPlayer("Herobrine");
        LoginGate gate = new LoginGate(now::get, backend(Boolean.FALSE), Set.of("AuthMe"), config(20, 300));

        gate.onJoin(player);
        assertThat(gate.isPending(player)).isTrue();
        assertThat(gate.isPending(other)).as("未登记的玩家不受影响").isFalse();
    }

    /** 名单里的默认值必须覆盖主流登录插件（改动名单等于改动兼容承诺）。 */
    @Test
    @DisplayName("默认名单包含 AuthMe / nLogin / LibreLogin / FastLogin / CatSeedLogin")
    void defaultPluginListCoversMainstream() {
        assertThat(List.copyOf(PluginConfig.LoginGateConfig.DEFAULT_PLUGINS))
                .contains("AuthMe", "nLogin", "LibreLogin", "FastLogin", "CatSeedLogin");
    }
}

package com.ft.radsurvival.compat;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

/**
 * {@link ShopGuard} 的单元测试（v1.6 箱子商店兼容）。
 *
 * <p><b>核心断言只有一条，但方向很重要</b>：只有「装了商店插件 <b>且</b> 容器挂牌」才让出限制。
 * 少了「装了商店插件」这个前提，任何服里插一块牌子就能绕过「只收农作物」的仓库限制；
 * 少了「挂牌」这个前提，就等于对所有发射器放开——两条都必须单独钉住。</p>
 */
class ShopGuardTest {

    private ServerMock server;
    private WorldMock world;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private Block place(int x, int y, int z, Material material) {
        Block block = world.getBlockAt(x, y, z);
        block.setType(material, false);
        return block;
    }

    @Test
    @DisplayName("没装商店插件 → 无论是否挂牌都不让出（零风险路径）")
    void inactiveWithoutShopPlugin() {
        Block dispenser = place(0, 64, 0, Material.DISPENSER);
        place(0, 65, 0, Material.OAK_SIGN);
        ShopGuard guard = new ShopGuard(true, Set.of());

        assertThat(guard.active()).isFalse();
        assertThat(guard.isShopContainer(dispenser)).isFalse();
    }

    @Test
    @DisplayName("配置关闭 skip-shop-containers → 装了商店插件也不让出（旧行为可回退）")
    void disabledByConfig() {
        Block dispenser = place(0, 64, 0, Material.DISPENSER);
        place(0, 65, 0, Material.OAK_SIGN);
        ShopGuard guard = new ShopGuard(false, Set.of("QuickShop-Hikari"));

        assertThat(guard.active()).isFalse();
        assertThat(guard.isShopContainer(dispenser)).isFalse();
    }

    @Test
    @DisplayName("装了商店插件 + 容器正上方立柱牌 → 视为商店，让出限制")
    void signOnTopCountsAsShop() {
        Block dispenser = place(0, 64, 0, Material.DISPENSER);
        place(0, 65, 0, Material.OAK_SIGN);
        ShopGuard guard = new ShopGuard(true, Set.of("QuickShop-Hikari"));

        assertThat(guard.active()).isTrue();
        assertThat(guard.isShopContainer(dispenser)).isTrue();
        assertThat(guard.detectedText()).isEqualTo("QuickShop-Hikari");
    }

    @Test
    @DisplayName("装了商店插件 + 侧面贴的墙牌 → 也视为商店（ChestShop 经典摆法）")
    void wallSignCountsAsShop() {
        Block dispenser = place(0, 64, 0, Material.DISPENSER);
        Block sign = place(1, 64, 0, Material.OAK_WALL_SIGN);
        // 墙牌的 facing = 牌子正面朝向 = 「从被贴的方块指向牌子」的方向。
        // 牌子在容器的东侧，所以它的正面朝东（EAST）；背面贴着容器。
        if (sign.getBlockData() instanceof org.bukkit.block.data.type.WallSign wall) {
            wall.setFacing(BlockFace.EAST);
            sign.setBlockData(wall, false);
        }
        ShopGuard guard = new ShopGuard(true, Set.of("ChestShop"));

        assertThat(guard.isShopContainer(dispenser)).isTrue();
    }

    @Test
    @DisplayName("墙牌朝相反方向（背面没贴着容器）→ 不算该容器的商店，限制保持生效")
    void wallSignFacingAwayDoesNotCount() {
        Block dispenser = place(0, 64, 0, Material.DISPENSER);
        Block sign = place(1, 64, 0, Material.OAK_WALL_SIGN);
        if (sign.getBlockData() instanceof org.bukkit.block.data.type.WallSign wall) {
            wall.setFacing(BlockFace.WEST); // 牌子贴在东边另一块方块上，只是挨着
            sign.setBlockData(wall, false);
        }
        ShopGuard guard = new ShopGuard(true, Set.of("ChestShop"));

        assertThat(guard.isShopContainer(dispenser)).isFalse();
    }

    @Test
    @DisplayName("装了商店插件但容器没挂牌 → 仍按制药台限制（不能靠「装了插件」白拿豁免）")
    void noSignKeepsRestriction() {
        Block dispenser = place(0, 64, 0, Material.DISPENSER);
        place(3, 64, 3, Material.OAK_SIGN); // 远处的牌子不算
        ShopGuard guard = new ShopGuard(true, Set.of("QuickShop-Hikari"));

        assertThat(guard.active()).isTrue();
        assertThat(guard.isShopContainer(dispenser)).isFalse();
    }

    @Test
    @DisplayName("null 方块安全返回 false（事件里读不到方块时不得抛穿回调）")
    void nullBlockIsSafe() {
        ShopGuard guard = new ShopGuard(true, Set.of("ChestShop"));
        assertThat(guard.isShopContainer(null)).isFalse();
    }
}

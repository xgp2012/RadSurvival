package com.ft.radsurvival.mockbukkit;

import static org.assertj.core.api.Assertions.assertThat;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import com.ft.radsurvival.RadSurvivalPlugin;
import com.ft.radsurvival.item.DustCraftStructure;
import com.ft.radsurvival.item.DustItemFactory;

/**
 * 箱子商店兼容的<b>接线</b>测试（v1.6）：{@code ShopGuard} 自己判得再准，只要没接进
 * {@code DustCraftGui.restrictable} 就等于没做。这里用生产对象验证接线，而不是复述判定：
 *
 * <ul>
 *   <li>同样的「发射器制药台」结构，没挂牌 → 仍受限制（旧行为不变）；</li>
 *   <li>挂了牌 + 装了 QuickShop-Hikari → 不再限制（让出给商店）；</li>
 *   <li>只是「装了商店插件」但没挂牌 → 仍受限制（不能白拿豁免）；</li>
 *   <li>让出物品流动<b>不影响合成本身</b>：木棍右键铁砧照样出品。</li>
 * </ul>
 *
 * <p><b>为什么不用 InventoryClickEvent</b>：MockBukkit 的
 * {@code SimpleInventoryView#convertSlot} 未实现，构造点击事件会抛
 * {@code UnimplementedOperationException}，于是「点击被取消没有」测不了。
 * 与其伪造一个假事件（那只是测假的），不如让生产代码暴露一个只读判定
 * （{@link com.ft.radsurvival.item.DustCraftGui#restrictsContainer}），
 * 让事件回调与测试共用同一行判断。</p>
 */
class ShopCompatMockBukkitTest {

    private ServerMock server;
    private WorldMock world;
    private RadSurvivalPlugin plugin;
    private PlayerMock player;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        // 必须在插件加载前存在：ShopGuard 在 onEnable 时探测一次
        MockBukkit.createMockPlugin("QuickShop-Hikari");
        plugin = MockBukkit.load(RadSurvivalPlugin.class);
        player = server.addPlayer("Shopper");
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    /** (100,64,100) 处的完整结构；{@code sign} = 是否在容器侧面贴一块商店牌。 */
    private Block buildStructure(boolean sign) {
        Block core = world.getBlockAt(100, 64, 100);
        core.setType(Material.DISPENSER);
        core.getRelative(BlockFace.UP).setType(Material.ANVIL);
        core.getRelative(BlockFace.DOWN).setType(Material.IRON_BLOCK);
        if (sign) {
            // 牌子只能贴**侧面**：正上方是铁砧（制药台结构要求），现实中店主也只能把
            // 商店牌挂在箱子/发射器的侧面。facing = 从容器指向牌子 = EAST。
            Block wall = core.getRelative(BlockFace.EAST);
            wall.setType(Material.OAK_WALL_SIGN);
            if (wall.getBlockData() instanceof org.bukkit.block.data.type.WallSign data) {
                data.setFacing(BlockFace.EAST);
                wall.setBlockData(data, false);
            }
        }
        return core;
    }

    private int countDust() {
        int n = 0;
        for (ItemStack stack : player.getInventory().getContents()) {
            if (DustItemFactory.isDust(stack)) {
                n += stack.getAmount();
            }
        }
        return n;
    }

    @Test
    @DisplayName("没挂牌：装载了商店插件的服务器上，制药台限制照常生效")
    void withoutSignRestrictionStillApplies() {
        Block core = buildStructure(false);

        assertThat(plugin.dustGui()).as("anti_dust 默认开启，GUI 应已装配").isNotNull();
        assertThat(plugin.dustGui().restrictsContainer(core))
                .as("没有牌子就不是商店：不能因为装了商店插件就全放开")
                .isTrue();
    }

    @Test
    @DisplayName("挂了牌的商店容器：让出限制（不打断别人家的商店）")
    void withSignRestrictionIsLifted() {
        Block core = buildStructure(true);

        assertThat(plugin.dustGui().restrictsContainer(core))
                .as("挂牌容器视为商店容器，必须让出物品流动")
                .isFalse();
    }

    @Test
    @DisplayName("商店让出不影响合成本身：之后木棍右键铁砧仍能产出药水")
    void shopContainerCanStillCraft() {
        Block core = buildStructure(true);
        assertThat(plugin.dustGui().restrictsContainer(core)).isFalse();

        DustCraftStructure.inventoryOf(core)
                .setItem(DustCraftStructure.CENTER_SLOT, new ItemStack(Material.WHEAT, 2));
        player.getInventory().setItemInMainHand(new ItemStack(Material.STICK));

        var event = new org.bukkit.event.player.PlayerInteractEvent(
                player, org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK,
                new ItemStack(Material.STICK, 1), core.getRelative(BlockFace.UP), BlockFace.UP);
        server.getPluginManager().callEvent(event);

        assertThat(countDust()).as("放开物品流动 != 关掉玩法").isEqualTo(1);
    }
}

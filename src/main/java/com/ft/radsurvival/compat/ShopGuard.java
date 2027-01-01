package com.ft.radsurvival.compat;

import java.util.Set;
import java.util.TreeSet;

import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.plugin.Plugin;

import com.ft.radsurvival.RadSurvivalPlugin;

/**
 * 箱子商店（QuickShop-Hikari / ChestShop / ShopChest / ShopKeepers …）兼容守卫。
 *
 * <p><b>要防的是什么</b>：本插件的抗尘埃药「制药台」是一台发射器/Dropper，而箱子商店插件
 * 允许玩家把商店挂在这类容器上（QuickShop 支持 dispenser/dropper 容器）。一旦两者落在
 * 同一台发射器上，{@code DustCraftGui} 的「只收农作物」限制就会把顾客买到的东西、
 * 店主的补货漏斗全部拦下来——表现为「商店突然不能用了」，而服主几乎不可能联想到辐射插件。</p>
 *
 * <p><b>判定口径（刻意保守）</b>：只有<b>同时</b>满足两条才让出限制——</p>
 * <ol>
 *   <li>服务器上确实装了名单里的箱子商店插件（没装就完全不走这条路，零风险）；</li>
 *   <li>容器上挂着告示牌（{@link #hasAttachedSign}）。这是所有箱子商店的经典形态：
 *       ChestShop 必须挂牌、QuickShop 默认挂牌（signless 模式除外）。</li>
 * </ol>
 *
 * <p><b>为什么不去调它们的 API</b>：各家的商店 API 都要额外依赖、而且「这个容器是不是商店」
 * 在运行时往往要先遍历全服商店索引；为了一个边缘冲突去背 4 家的 API 不划算。
 * 挂牌判定是可解释的、零依赖的，代价是「signless 商店仍会被拦」——这一种会在
 * {@code /rad status} 说明里被点明，服主可以用 {@code anti_dust.skip-shop-containers: false}
 * 或把商店挪到普通箱子来解决。</p>
 *
 * <p><b>被利用的风险</b>：玩家可以给自己的发射器插一块牌子来绕过「只收农作物」的限制。
 * 该限制原本是为了防止「发射器变免费 9 格仓库」，而玩家想达到同样目的只需另放一台发射器，
 * 所以这里的让出不会引入新的实质能力；换来的是「绝不打断别人的商店」。</p>
 */
public final class ShopGuard {

    /** 认可的箱子商店插件名（Bukkit 插件名，大小写不敏感）。 */
    public static final Set<String> SHOP_PLUGINS =
            Set.of("QuickShop-Hikari", "QuickShop", "ChestShop", "ShopChest", "ShopKeepers",
                    "ExcellentShop", "ShopGUIPlus", "GUIShop");

    private final Set<String> detected;
    private final boolean enabled;

    /** 生产构造：探测服务器上实际装了哪些商店插件。 */
    public ShopGuard(RadSurvivalPlugin plugin, boolean enabled) {
        this.enabled = enabled;
        this.detected = detect(plugin);
    }

    /** 测试构造：直接指定「已装哪些商店插件」。 */
    ShopGuard(boolean enabled, Set<String> detected) {
        this.enabled = enabled;
        this.detected = Set.copyOf(detected);
    }

    private static Set<String> detect(RadSurvivalPlugin plugin) {
        Set<String> hits = new TreeSet<>();
        for (String name : SHOP_PLUGINS) {
            try {
                Plugin found = plugin.getServer().getPluginManager().getPlugin(name);
                if (found != null && found.isEnabled()) {
                    hits.add(found.getName());
                }
            } catch (RuntimeException ignored) {
                // 插件管理器异常不应影响核心：跳过该候选
            }
        }
        return Set.copyOf(hits);
    }

    /** 是否装了商店插件（没装 → {@link #isShopContainer} 恒 false）。 */
    public boolean active() {
        return enabled && !detected.isEmpty();
    }

    /** 探测到的商店插件名（逗号分隔）。 */
    public String detectedText() {
        return String.join(", ", detected);
    }

    /**
     * 该容器是否应当让出（= 是别人家的商店，别拦它的物品流动）。
     *
     * <p>返回 true 时 {@code DustCraftGui} 会跳过「只收农作物」「漏斗禁入」两条限制，
     * 但<b>不影响合成本身</b>：结构成立时木棍右键铁砧照样能产出药水。</p>
     */
    public boolean isShopContainer(Block block) {
        if (!active() || block == null) {
            return false;
        }
        try {
            return hasAttachedSign(block);
        } catch (RuntimeException ex) {
            // 区块未加载/方块读取异常：宁可按「不是商店」处理（保持限制生效），
            // 也不要因为读不到牌子就把一台真正的制药台放开。
            return false;
        }
    }

    /**
     * 容器本体或紧邻的 6 个面上是否有告示牌。
     *
     * <p>覆盖两种经典摆法：牌子直接贴在容器侧面（wall sign），或立在容器正上方。</p>
     */
    private static boolean hasAttachedSign(Block block) {
        for (BlockFace face : new BlockFace[] {
                BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST,
                BlockFace.UP, BlockFace.DOWN}) {
            Block neighbour = block.getRelative(face);
            if (!isSign(neighbour)) {
                continue;
            }
            // 侧面牌必须是「贴在这个方块上」的墙牌，而不是碰巧挨着的独立立柱牌
            if (neighbour.getBlockData() instanceof WallSign wallSign) {
                if (wallSign.getFacing() == face) {
                    return true;
                }
            } else {
                return true; // 立在正上方/正下方的立柱牌：按商店处理
            }
        }
        return false;
    }

    private static boolean isSign(Block block) {
        return Tag.ALL_SIGNS.isTagged(block.getType());
    }
}

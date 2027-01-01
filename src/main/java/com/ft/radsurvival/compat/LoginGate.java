package com.ft.radsurvival.compat;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import com.ft.radsurvival.RadSurvivalPlugin;
import com.ft.radsurvival.config.PluginConfig;

/**
 * 登录宽限门（v1.6）：玩家「连上了但还没通过登录插件的验证」期间，冻结辐射结算。
 *
 * <p><b>要解决的问题</b>：装了 AuthMe / nLogin / LibreLogin 这类登录插件时，玩家加入后
 * 会停在「输入密码」的界面里——此时插件通常会锁住移动与交互，但<b>不会</b>暂停
 * 其它插件的主循环。本插件的日晒辐射照常结算的话，玩家会在打字的过程中掉血甚至死亡，
 * 而死亡提示看起来完全是本插件的锅。这不是「功能不兼容」，但确实是服主最先撞上的体验事故。</p>
 *
 * <p><b>两条互补的判定</b>：</p>
 * <ol>
 *   <li><b>API 探测（精确）</b>：检测到 AuthMe 系 v3 API（AuthMe 本体或 nLogin 的
 *       AuthMe-API 兼容层）时，直接问 {@code isAuthenticated(player)}；
 *       {@code false} = 仍在登录界面 → 冻结。</li>
 *   <li><b>时间宽限（兜底）</b>：对没有公开 API 的登录插件（LibreLogin / CatSeedLogin /
 *       各类国产登录），只按「加入后的头 N 秒」冻结。N 就是服主输入密码需要的时间。</li>
 * </ol>
 *
 * <p><b>为什么必须有 {@code max-pending-seconds} 上限</b>：API 探测回答 {@code false} 时
 * 我们无法区分「还没登录」与「这个玩家的会话状态坏了」。若不加时间上限，一个永久
 * {@code false} 的探测结果就会让该玩家<b>永久免疫</b>辐射——那等于悄悄关掉了核心玩法。
 * 上限到点后一律开始结算，并在 {@code /rad status} 里暴露人数，便于服主发现异常。</p>
 *
 * <p><b>只在「确实装了登录插件」时生效</b>：一个没装登录插件的服，玩家加入 1 秒内就该正常
 * 挨晒；若一律宽限 N 秒，等于把「刚进服的第一个 N 秒」变成安全区，会改变原版手感。
 * 因此 {@link #active()} 为 false 时本类恒返回「不需要冻结」。</p>
 *
 * <p><b>线程</b>：join/quit 与结算都在主线程；内部表用并发容器只是为了测试可见性。</p>
 */
public final class LoginGate {

    /** 玩家加入时刻（毫秒）。quit 移除，避免 UUID 表无界增长。 */
    private final Map<UUID, Long> joinedAt = new ConcurrentHashMap<>();

    private final RadSurvivalPlugin plugin;
    private final LongSupplier clock;

    /** 已解析的 AuthMe 系后端；null = 没有该 API（只走时间宽限）。 */
    private final AuthBackend backend;

    /** 当前是否装了任一被认可的登录插件（构造时定，插件不会在运行中凭空出现）。 */
    private final Set<String> detectedPlugins;
    /** 配置快照（构造时取一次；reload 会重建本对象，所以不需要每次读配置）。 */
    private final PluginConfig.LoginGateConfig config;

    /**
     * 生产构造：按 {@code login_gate.plugins} 名单探测服务器上实际装了哪些登录插件，
     * 并尝试解析 AuthMe 系 API。
     */
    public LoginGate(RadSurvivalPlugin plugin) {
        this(plugin, System::currentTimeMillis);
    }

    /** 测试构造：注入时钟（避免靠 Thread.sleep 等真实时间）。 */
    LoginGate(RadSurvivalPlugin plugin, LongSupplier clock) {
        this.plugin = plugin;
        this.clock = clock;
        PluginConfig cfg = plugin.config();
        this.config = cfg == null ? PluginConfig.LoginGateConfig.fallback() : cfg.loginGate();
        // 只探测一次：插件列表既用于「是否激活」，也用于找能提供 AuthMe API 的那一个
        java.util.List<Plugin> owners = detectPlugins(plugin, config.plugins());
        this.detectedPlugins = namesOf(owners);
        this.backend = resolveBackend(owners);
    }

    /** 测试构造：注入后端与「已有插件」集合，完全不触碰服务器插件管理器。 */
    LoginGate(LongSupplier clock, AuthBackend backend, Set<String> detectedPlugins,
              PluginConfig.LoginGateConfig config) {
        this.plugin = null;
        this.clock = clock;
        this.backend = backend;
        this.detectedPlugins = Set.copyOf(detectedPlugins);
        this.config = config;
    }

    // ------------------------------------------------------------------ 探测

    /** 名单 → 服务器上实际存在且已启用的插件实例（按名字排序后的有序映射）。 */
    private static java.util.List<Plugin> detectPlugins(RadSurvivalPlugin plugin, Set<String> wanted) {
        java.util.List<Plugin> hits = new java.util.ArrayList<>();
        for (String name : wanted) {
            try {
                Plugin found = plugin.getServer().getPluginManager().getPlugin(name);
                if (found != null && found.isEnabled()) {
                    hits.add(found);
                }
            } catch (RuntimeException ignored) {
                // 插件管理器在极端时序下可能抛错：忽略该候选，不影响其它候选
            }
        }
        return hits;
    }

    /**
     * 在检测到的插件里找「第一个暴露 AuthMe v3 API」的，用它自己的类加载器解析。
     *
     * <p>为什么必须逐个试：Bukkit 各插件类加载器互不可见（详见
     * {@link AuthMeBackend} 的类注释），只有插件<b>自己</b>的加载器能载入它的类。</p>
     */
    private static AuthBackend resolveBackend(java.util.List<Plugin> owners) {
        for (Plugin owner : owners) {
            AuthBackend backend = AuthMeBackend.tryCreate(owner);
            if (backend != null) {
                return backend;
            }
        }
        return null;
    }

    private static Set<String> namesOf(java.util.List<Plugin> owners) {
        Set<String> names = new TreeSet<>();
        for (Plugin owner : owners) {
            names.add(owner.getName());
        }
        return Set.copyOf(names);
    }

    // ------------------------------------------------------------------ 生命周期

    /** 玩家加入：登记时刻（主线程，PlayerSessionListener 调用）。 */
    public void onJoin(Player player) {
        if (!active()) {
            return;
        }
        joinedAt.put(player.getUniqueId(), clock.getAsLong());
    }

    /** 玩家退出：清登记（PAPI/命令不会读到陈旧状态）。 */
    public void onQuit(Player player) {
        joinedAt.remove(player.getUniqueId());
    }

    /** reload 时清空（避免旧配置的宽限窗口延续到新配置）。 */
    public void clear() {
        joinedAt.clear();
    }

    // ------------------------------------------------------------------ 判定

    /** 是否装了被认可的登录插件（false = 本门完全旁路）。 */
    public boolean active() {
        return !detectedPlugins.isEmpty();
    }

    /**
     * 该玩家此刻是否应当被冻结（true = 不结算、不累积、不掉血）。
     *
     * <p>判定顺序：未激活 → false；无加入记录（插件启用前就在线）→ false；
     * 有 API 且明确已登录 → false；有 API 且明确未登录 → true（受上限约束）；
     * 其余（无 API / API 抛错）→ 只在宽限窗口内为 true。</p>
     */
    public boolean isPending(Player player) {
        if (!active()) {
            return false;
        }
        UUID id = player.getUniqueId();
        Long joined = joinedAt.get(id);
        if (joined == null) {
            return false; // 没有加入记录：可能是插件热启用时的在线玩家，不臆造冻结
        }
        long graceMillis = config.graceSeconds() * 1000L;
        long maxMillis = config.maxPendingSeconds() * 1000L;
        long elapsed = Math.max(0L, clock.getAsLong() - joined);

        if (backend != null) {
            Boolean authenticated = backend.isAuthenticated(player);
            if (Boolean.TRUE.equals(authenticated)) {
                joinedAt.remove(id); // 已登录：不必再问，省掉后续每轮的反射
                return false;
            }
            if (Boolean.FALSE.equals(authenticated)) {
                // 明确未登录：完整冻结，但绝不超过上限（防止状态坏掉导致永久免疫）
                return elapsed < Math.max(graceMillis, maxMillis);
            }
        }
        // 无 API 或 API 无法判定：只护住「输密码的那几秒」
        return elapsed < graceMillis;
    }

    /** 当前登记在案的待验证玩家数（`/rad status` 与测试读口）。 */
    public int pendingCount() {
        return joinedAt.size();
    }

    /** 探测到的登录插件名（逗号分隔、按名字排序；未检测到为空串）。 */
    public String detectedText() {
        // 排序只为「日志/status 每次读都一个样」：Set.copyOf 不保证顺序，
        // 同一个服重启两次可能打印不同的插件次序，排障时容易误以为配置变了。
        return java.util.Arrays.stream(detectedPlugins.toArray(new String[0]))
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .collect(java.util.stream.Collectors.joining(", "));
    }

    /** 后端名（无 API 时为 null）。 */
    public String backendName() {
        return backend == null ? null : backend.name();
    }

    /** 单行摘要，供启动日志与 `/rad status` 复用同一口径。 */
    public String describe() {
        if (!active()) {
            return "未检测到登录插件（不冻结）";
        }
        String backendText = backend == null ? "无公开 API，仅时间宽限" : "探测 " + backend.name();
        return "已检测到 " + detectedText() + " · " + backendText
                + " · 宽限 " + config.graceSeconds() + "s · 上限 " + config.maxPendingSeconds() + "s";
    }
}

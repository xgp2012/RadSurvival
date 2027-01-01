package com.ft.radsurvival.compat;

import java.lang.reflect.Method;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * AuthMe 系登录插件的探测后端：{@code fr.xephi.authme.api.v3.AuthMeApi#getInstance()}
 * → {@code isAuthenticated(Player)}。
 *
 * <p><b>为什么只认这一条链</b>：AuthMe Reloaded 自 5.6 起提供 v3 API，是这一生态里唯一
 * 长期稳定、且有公开文档的表达式；<b>nLogin 也提供 AuthMe API 兼容层</b>
 * （nickuc-com/nLogin-AuthMeAPI，实现同一组 {@code fr.xephi.authme.api.v3} 接口），
 * 所以这一条链同时覆盖 AuthMe 与 nLogin 两家的「已登录」判定。其他登录插件
 * （LibreLogin / CatSeedLogin / 各类国产登录）没有可依赖的公开 API，只能靠
 * {@link LoginGate} 的时间宽限窗口兜底——这是刻意的取舍：不去猜别家内部类名，
 * 猜错的表现是「反射永不命中」，比没有更糟（看起来支持了，其实没生效）。</p>
 *
 * <p><b>必须用对方的类加载器（关键）</b>：Bukkit 各插件由独立
 * {@code PluginClassLoader} 加载，<b>互不可见</b>。因此
 * {@code Class.forName("fr.xephi.authme.api.v3.AuthMeApi")} 写在我们的类里永远
 * {@code ClassNotFoundException}——它只查我们自己的加载器。正确做法是拿到对方的
 * {@link Plugin} 实例，用 {@code plugin.getClass().getClassLoader()} 去载入。
 * 这条曾经写错过的细节如果没被发现，整个兼容层就是一段「静默不生效」的死代码。</p>
 *
 * <p><b>全反射，不引依赖</b>：AuthMe 不在本工程的 compileOnly 依赖里，也没有必要加——
 * 加依赖会把「插件缺 AuthMe」变成类加载问题；反射则把「AuthMe 没有/版本不对」变成
 * 一个可降级的 {@code null}。</p>
 *
 * <p><b>解析一次，调用多次</b>：{@link #getInstance} 与 {@link #isAuthenticated} 两个
 * {@link Method} 在构造时解析并缓存，每轮结算只做一次 {@code invoke}。</p>
 */
final class AuthMeBackend implements AuthBackend {

    /** AuthMe v3 API 入口类（AuthMe 与 nLogin 的 AuthMe-API 兼容层共用此名）。 */
    static final String API_CLASS = "fr.xephi.authme.api.v3.AuthMeApi";

    private final String ownerName;
    private final Method getInstance;
    private final Method isAuthenticated;

    private AuthMeBackend(String ownerName, Method getInstance, Method isAuthenticated) {
        this.ownerName = ownerName;
        this.getInstance = getInstance;
        this.isAuthenticated = isAuthenticated;
    }

    /**
     * 用「装载该插件的那把类加载器」解析 AuthMe API。
     *
     * @param owner 服务器上实际存在、且已启用的登录插件（AuthMe / nLogin …）
     * @return 可用的后端；类缺失 / 签名不符 / 初始化抛错 时返回 {@code null}（调用方按「无后端」降级）
     */
    static AuthBackend tryCreate(Plugin owner) {
        if (owner == null) {
            return null;
        }
        try {
            ClassLoader loader = owner.getClass().getClassLoader();
            Class<?> api = Class.forName(API_CLASS, false, loader);
            Method getInstance = api.getMethod("getInstance");
            Method isAuthenticated = api.getMethod("isAuthenticated", Player.class);
            // 立刻探一次：类在但 getInstance() 返回 null（登录插件还在初始化）时不要留下假后端
            if (getInstance.invoke(null) == null) {
                return null;
            }
            return new AuthMeBackend(owner.getName(), getInstance, isAuthenticated);
        } catch (Throwable ignored) {
            // ClassNotFoundException / NoSuchMethodException / 初始化异常 —— 一律视为「没有此 API」。
            // 刻意不记日志：登录插件没有 AuthMe 兼容层是最常见的正常情形，不是错误。
            return null;
        }
    }

    @Override
    public String name() {
        return ownerName;
    }

    @Override
    public Boolean isAuthenticated(Player player) {
        try {
            Object instance = getInstance.invoke(null);
            if (instance == null) {
                return null; // 登录插件正在重载/未就绪：交给宽限窗口判断
            }
            return (Boolean) isAuthenticated.invoke(instance, player);
        } catch (Throwable ignored) {
            return null; // 签名漂移/内部异常：退化为「无法判定」，绝不当成已登录
        }
    }
}

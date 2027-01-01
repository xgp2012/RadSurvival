package com.ft.radsurvival.compat;

import org.bukkit.entity.Player;

/**
 * 登录类插件（AuthMe / nLogin / LibreLogin …）的「该玩家是否已通过身份验证」探测接口。
 *
 * <p><b>为什么需要这层抽象</b>：这类插件没有统一 API，各家用各自的类名与方法链；
 * 而它们的共同语义是一致的——「玩家已连接、但还没输入密码」的这段时间里，玩家不能移动、
 * 不能聊天、通常也被限制交互。如果此时辐射照常结算，玩家会在打字的过程中被日晒晒死，
 * 且死亡原因看起来完全是插件的错。</p>
 *
 * <p>因此本插件只需要一个布尔问题：「这个玩家现在算『真正在线』吗？」各插件用不同的
 * {@link AuthBackend} 实现回答它，{@link LoginGate} 只消费答案。</p>
 *
 * <p><b>实现约束</b>：</p>
 * <ul>
 *   <li>实现类必须能在<b>目标插件缺席</b>时安全地「不可用」——不能因为类缺失就让
 *       整个插件启动失败（{@link ReflectiveAuthBackend} 用反射解决，见该类注释）；</li>
 *   <li>方法可能被主线程高频调用（每轮结算一次/人），实现必须足够便宜——
 *       反射句柄应解析一次后缓存，而不是每次调用都 {@code getMethod}；</li>
 *   <li>任何异常都按「未知」处理：调用方 {@link LoginGate} 会把「未知」降级成
 *       按宽限窗口判断，而不是把玩家判成已登录。宁可多护几秒，也不要在登录界面上打死人。</li>
 * </ul>
 */
public interface AuthBackend {

    /** 供日志/`/rad status` 展示的插件名（如 {@code AuthMe}）。 */
    String name();

    /**
     * 该玩家是否已通过身份验证。
     *
     * @param player 在线玩家（主线程）
     * @return {@code true}=已登录；{@code false}=未登录；{@code null}=无法判定（API 抛错/签名不符）
     */
    Boolean isAuthenticated(Player player);
}

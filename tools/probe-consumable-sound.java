import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;

/**
 * 离线探针：证明 {@code Consumable.Builder#sound} 在不同 paper-api 版本上的签名，
 * 以及 {@code Sound.valueOf("ENTITY_GENERIC_DRINK")} 在无服务端环境下是否可用。
 *
 * <p>用途：{@code DustItemFactory#applyConsumeSound} 的「26.4+ 走 Sound 分支」
 * 无法在 1.21.11 的测试类路径上验证，也无法在没有在线玩家时用 RCON 触发，
 * 所以用这个探针直接对 26.4.1 的 API jar 做签名级取证。</p>
 *
 * <p>用法（必须用能读该 class 文件版本的 JDK，26.x 需要 25）：</p>
 * <pre>
 * D:\java25\bin\java.exe -cp &lt;paper-api.jar&gt; tools\probe-consumable-sound.java
 * </pre>
 */
public final class ProbeConsumableSound {

    public static void main(String[] args) throws Exception {
        Class<?> builder = Class.forName("io.papermc.paper.datacomponent.item.Consumable$Builder");
        System.out.println("== " + builder.getName());

        boolean sawKey = false;
        boolean sawSound = false;
        for (Method m : builder.getMethods()) {
            if (!m.getName().equals("sound")) {
                continue;
            }
            Class<?> p = m.getParameterTypes()[0];
            System.out.println("   sound(" + p.getName() + ")");
            sawKey |= p.getName().equals("net.kyori.adventure.key.Key");
            sawSound |= p.getName().equals("org.bukkit.Sound");
        }
        System.out.println("   has sound(Key)   = " + sawKey);
        System.out.println("   has sound(Sound) = " + sawSound);

        // 判定：applyConsumeSound 会走哪条分支（先判分支，再做需要真机环境的探测）
        String branch;
        if (sawKey) {
            branch = "Key 分支（1.21.11 ~ 26.3）";
        } else if (sawSound) {
            branch = "Sound 分支（26.4+）";
        } else {
            branch = "两条都不命中 → 降级为默认音效并打一次 WARNING";
        }
        System.out.println("== applyConsumeSound 在本 API 上会走：" + branch);

        // 参数本身两端都在：验证「不反射造参数」这一设计前提。
        // 注意 Sound.<clinit> 会去要 Bukkit 注册表，离线 JVM 里必然抛 Error——
        // 真机上注册表由服务端提供，不受影响。所以这里只证明「签名在」，并如实标注取不到实例。
        try {
            Class<?> sound = Class.forName("org.bukkit.Sound");
            Method valueOf = sound.getMethod("valueOf", String.class);
            System.out.println("== Sound.valueOf(String) static=" + Modifier.isStatic(valueOf.getModifiers()));
            Object drink = valueOf.invoke(null, "ENTITY_GENERIC_DRINK");
            System.out.println("   ENTITY_GENERIC_DRINK = " + drink);
        } catch (Throwable t) {
            System.out.println("== Sound 探测：离线无注册表，未能实例化（" + t.getClass().getSimpleName()
                    + "）——真机由服务端注册表提供，不影响本判定");
        }

        boolean ok = sawKey ^ sawSound; // 两种签名必须恰好存在一种
        System.out.println("== RESULT " + (ok ? "OK" : "FAIL"));
        if (!ok) {
            System.exit(1);
        }
    }
}

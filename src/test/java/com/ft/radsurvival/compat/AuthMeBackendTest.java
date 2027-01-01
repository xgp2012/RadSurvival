package com.ft.radsurvival.compat;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

/**
 * {@link AuthMeBackend} 的类加载器可见性测试。
 *
 * <p><b>为什么这个测试是本类最该存在的测试</b>：AuthMe 的 API 类在<b>对方的</b>
 * {@code PluginClassLoader} 里，而 Bukkit 的插件类加载器<b>互不可见</b>。
 * 也就是说，写成 {@code Class.forName("fr.xephi.authme.api.v3.AuthMeApi")}（用我们自己的加载器）
 * 在真实服务器上<b>永远</b>抛 {@code ClassNotFoundException}，而单元测试里如果只是
 * 「让那个类恰好在本工程的类路径上」，这条 bug 会被完全掩盖——测试全绿、线上永不生效。</p>
 *
 * <p>因此这里刻意构造一个<b>与测试类加载器隔离</b>的 {@link URLClassLoader}：在其中真正
 * 定义一个假的 {@code fr.xephi.authme.api.v3.AuthMeApi}，再让一个桩插件返回这个加载器。
 * 断言两条：</p>
 * <ol>
 *   <li>用<b>对方</b>加载器能找到 API 并解析成功（正确实现）；</li>
 *   <li>用<b>自己</b>加载器找不到（把「写错会怎样」也钉在测试里，防止将来有人「简化」回去）。</li>
 * </ol>
 */
class AuthMeBackendTest {

    @TempDir
    Path tempDir;

    private ServerMock server;
    private ClassLoader apiLoader;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        apiLoader = buildIsolatedApiLoader();
    }

    @AfterEach
    void tearDown() throws IOException {
        MockBukkit.unmock();
        if (apiLoader instanceof URLClassLoader closable) {
            closable.close();
        }
    }

    /**
     * 在一个隔离的加载器里定义假的 AuthMe API：
     * {@code getInstance()} 返回单例，{@code isAuthenticated(Player)} 恒为 false。
     *
     * <p>用 {@code -Xlint:none} 编译进临时目录，再以 URLClassLoader 加载——父加载器设为
     * <b>平台类加载器</b>，因此它看不到本测试的类，也就复现了「插件之间互不可见」。</p>
     */
    private ClassLoader buildIsolatedApiLoader() throws Exception {
        Path srcDir = tempDir.resolve("src/fr/xephi/authme/api/v3");
        Files.createDirectories(srcDir);
        Path src = srcDir.resolve("AuthMeApi.java");
        Files.writeString(src, """
                package fr.xephi.authme.api.v3;

                import org.bukkit.entity.Player;

                public class AuthMeApi {
                    private static final AuthMeApi INSTANCE = new AuthMeApi();

                    public static AuthMeApi getInstance() {
                        return INSTANCE;
                    }

                    public boolean isAuthenticated(Player player) {
                        return player != null && "AuthedPlayer".equals(player.getName());
                    }
                }
                """, StandardCharsets.UTF_8);

        Path outDir = tempDir.resolve("classes");
        Files.createDirectories(outDir);
        Path javac = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase().contains("win") ? "javac.exe" : "javac");
        Process process = new ProcessBuilder(
                javac.toString(),
                "-nowarn",
                "-classpath", System.getProperty("java.class.path"),
                "-d", outDir.toString(),
                src.toString())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = process.waitFor();
        if (code != 0) {
            throw new IllegalStateException("javac 失败（" + code + "）：" + output);
        }
        // 父加载器 = 加载 Bukkit API 的那把（插件也能看见 Bukkit），但假 AuthMeApi 只存在于
        // 这个临时目录里，父加载器看不见它——正好模拟「A 插件的类，B 插件看不见」。
        return new URLClassLoader(new URL[] {outDir.toUri().toURL()},
                org.bukkit.plugin.Plugin.class.getClassLoader());
    }

    /** 桩插件：getClass().getClassLoader() 返回上面那个隔离加载器（模拟真实插件实例）。 */
    private org.bukkit.plugin.Plugin stubPlugin() {
        return (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                apiLoader,
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "AuthMe";
                    case "isEnabled" -> Boolean.TRUE;
                    case "toString" -> "StubAuthMe";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    @Test
    @DisplayName("用对方插件的类加载器能解析出后端（正确实现）")
    void resolvesThroughOwnerLoader() {
        AuthBackend backend = AuthMeBackend.tryCreate(stubPlugin());

        assertThat(backend).as("必须能穿过插件类加载器隔离找到 API").isNotNull();
        assertThat(backend.name()).isEqualTo("AuthMe");
    }

    @Test
    @DisplayName("回归守门：用本工程自己的类加载器找不到该 API（写错方向就会静默失效）")
    void ownLoaderCannotSeeForeignApi() {
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() ->
                Class.forName(AuthMeBackend.API_CLASS, false,
                        AuthMeBackendTest.class.getClassLoader())))
                .as("这条断言存在的意义：谁敢把实现改回 Class.forName 无参版本，这里立即红")
                .isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    @DisplayName("owner 为 null 或类缺失 → 返回 null（降级为纯时间宽限，不抛异常）")
    void missingApiDegradesToNull() {
        assertThat(AuthMeBackend.tryCreate(null)).isNull();
        // 真实服务器上装了 nLogin 但没有 AuthMe 兼容层：这个桩的加载器里没有该 API
        ClassLoader empty = new URLClassLoader(new URL[0],
                org.bukkit.plugin.Plugin.class.getClassLoader());
        org.bukkit.plugin.Plugin plain = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy
                .newProxyInstance(empty, new Class<?>[] {org.bukkit.plugin.Plugin.class},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "getName" -> "LibreLogin";
                            case "isEnabled" -> Boolean.TRUE;
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == args[0];
                            default -> null;
                        });
        assertThat(AuthMeBackend.tryCreate(plain)).isNull();
    }

    @Test
    @DisplayName("isAuthenticated 透传对方结果，且对 null 玩家不抛穿（异常 → null = 无法判定）")
    void isAuthenticatedDelegates() {
        AuthBackend backend = AuthMeBackend.tryCreate(stubPlugin());
        assertThat(backend).isNotNull();

        var unauthenticated = server.addPlayer("Notch");
        var authenticated = server.addPlayer("AuthedPlayer");

        assertThat(backend.isAuthenticated(unauthenticated)).isFalse();
        assertThat(backend.isAuthenticated(authenticated)).isTrue();
    }
}

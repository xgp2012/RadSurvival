package com.ft.radsurvival.updater;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 扁平配置解析：坏键必须**被说出来**，不能被静默忽略。 */
class UpdaterConfigTest {

    @Test
    @DisplayName("空文本 = 全默认值，且不产生告警")
    void defaults() {
        UpdaterConfig config = UpdaterConfig.parse("");

        assertThat(config.enabled()).isTrue();
        assertThat(config.repo()).isEqualTo("xgp2012/RadSurvival");
        assertThat(config.checkIntervalHours()).isEqualTo(6);
        assertThat(config.requireChecksum()).isTrue();
        assertThat(config.targetJarName()).isEqualTo("RadSurvival.jar");
        assertThat(config.expectedPluginName()).isEqualTo("RadSurvival");
        assertThat(config.hasToken()).isFalse();
        assertThat(config.warnings()).isEmpty();
    }

    @Test
    @DisplayName("正常键值 + 注释 + 引号")
    void parsesValues() {
        UpdaterConfig config = UpdaterConfig.parse("""
                # 注释行
                enabled: false
                repo: "someone/RadSurvival"   # 行内注释
                check-interval-hours: 12
                require-checksum: no
                target-jar: 'MySurvival.jar'
                expected-plugin-name: MySurvival
                github-token: 'ghp_xxx'
                """);

        assertThat(config.enabled()).isFalse();
        assertThat(config.repo()).isEqualTo("someone/RadSurvival");
        assertThat(config.checkIntervalHours()).isEqualTo(12);
        assertThat(config.requireChecksum()).isFalse();
        assertThat(config.targetJarName()).isEqualTo("MySurvival.jar");
        assertThat(config.expectedPluginName()).isEqualTo("MySurvival");
        assertThat(config.hasToken()).isTrue();
        assertThat(config.warnings()).isEmpty();
    }

    @Test
    @DisplayName("未知键 / 无法识别的行 → 记 warning，但不影响其它键")
    void unknownKeysWarn() {
        UpdaterConfig config = UpdaterConfig.parse("""
                repo: a/b
                这一行不是 key value
                no-such-key: 1
                """);

        assertThat(config.repo()).isEqualTo("a/b");
        assertThat(config.warnings())
                .anyMatch(w -> w.contains("无法识别"))
                .anyMatch(w -> w.contains("no-such-key"));
    }

    @Test
    @DisplayName("类型错误回退默认值并告警（不静默吞掉）")
    void badTypesFallBack() {
        UpdaterConfig config = UpdaterConfig.parse("""
                check-interval-hours: 六小时
                require-checksum: 也许
                """);

        assertThat(config.checkIntervalHours()).isEqualTo(6);
        assertThat(config.requireChecksum()).isTrue();
        assertThat(config.warnings())
                .anyMatch(w -> w.contains("check-interval-hours"))
                .anyMatch(w -> w.contains("require-checksum"));
    }

    @Test
    @DisplayName("负数间隔按 0 处理（= 只在启动时检查）")
    void negativeInterval() {
        UpdaterConfig config = UpdaterConfig.parse("check-interval-hours: -3");

        assertThat(config.checkIntervalHours()).isZero();
        assertThat(config.warnings()).anyMatch(w -> w.contains("不能为负"));
    }

    @Test
    @DisplayName("target-jar 会拼接进文件路径：挡掉目录穿越")
    void targetJarPathTraversalRejected() {
        for (String evil : new String[] {"../evil.jar", "/etc/evil.jar", "sub/dir/x.jar", "x.txt"}) {
            UpdaterConfig config = UpdaterConfig.parse("target-jar: '" + evil + "'");

            assertThat(config.targetJarName())
                    .as("恶意/非法 target-jar 应回退默认值：" + evil)
                    .isEqualTo("RadSurvival.jar");
            assertThat(config.warnings()).isNotEmpty();
        }
    }

    @Test
    @DisplayName("URL 里的 # 不算注释起点")
    void hashInUrlNotComment() {
        UpdaterConfig config = UpdaterConfig.parse("repo: owner/repo#frag");

        assertThat(config.repo()).isEqualTo("owner/repo#frag");
    }

    @Test
    @DisplayName("生成的默认配置文件本身能解析回默认值（模板不能自相矛盾）")
    void defaultFileRoundTrips() {
        UpdaterConfig parsed = UpdaterConfig.parse(UpdaterConfig.defaultFileContent());

        assertThat(parsed.warnings()).isEmpty();
        assertThat(parsed.enabled()).isEqualTo(UpdaterConfig.defaults().enabled());
        assertThat(parsed.repo()).isEqualTo(UpdaterConfig.defaults().repo());
        assertThat(parsed.checkIntervalHours()).isEqualTo(UpdaterConfig.defaults().checkIntervalHours());
        assertThat(parsed.requireChecksum()).isEqualTo(UpdaterConfig.defaults().requireChecksum());
        assertThat(parsed.targetJarName()).isEqualTo(UpdaterConfig.defaults().targetJarName());
        assertThat(parsed.expectedPluginName()).isEqualTo(UpdaterConfig.defaults().expectedPluginName());
        // 模板里 token 是空串 → 视为未配置
        assertThat(parsed.hasToken()).isFalse();
    }
}

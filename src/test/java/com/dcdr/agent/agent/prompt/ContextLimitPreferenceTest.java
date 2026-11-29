package com.dcdr.agent.agent.prompt;

import com.dcdr.agent.config.AgentProperties;
import com.dcdr.agent.entity.UserEntity;
import com.dcdr.agent.model.registry.ModelRegistry;
import com.dcdr.agent.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「上下文长度」档位的规则测试(V3.4)。
 *
 * <p>锁的是两件事: <b>部署默认值必须出现在档位里</b>(否则用户点了「跟随默认」之后,
 * 下拉框找不到与生效值对应的项, 会显示成空白), 以及<b>档位升序去重</b>
 * (顺序错乱的下拉框会让人以为选错了档)。
 *
 * <p>{@code UserRepository} 传 null: 本测试只碰部署默认值与档位拼装, 不读写用户偏好。
 */
class ContextLimitPreferenceTest {

    private static ContextLimitPreference preference(int deploymentDefault) {
        return preference(deploymentDefault, new ModelRegistry());
    }

    private static ContextLimitPreference preference(int deploymentDefault, ModelRegistry registry) {
        return new ContextLimitPreference(null, registry, props(deploymentDefault));
    }

    private static AgentProperties props(int deploymentDefault) {
        AgentProperties props = new AgentProperties();
        props.getMemory().setContextTokenLimit(deploymentDefault);
        return props;
    }

    @Test
    @DisplayName("首项是「跟随默认」且 value=null —— 界面靠它清除个人设置")
    void firstOptionIsFollowDefault() {
        List<ContextLimitPreference.Option> options = preference(300_000).options(null);

        assertNull(options.get(0).value());
        assertTrue(options.get(0).label().contains("跟随默认"));
        assertTrue(options.size() > 1, "除默认项外还要有可选档位");
    }

    @Test
    @DisplayName("部署默认值不在预设阶梯里时也要并入, 并保持升序")
    void includesDeploymentDefaultInOrder() {
        // 120000 不在 {32K,128K,200K,300K,1M} 里
        List<ContextLimitPreference.Option> options = preference(120_000).options(null);

        List<Integer> values = options.stream()
                .map(ContextLimitPreference.Option::value)
                .filter(v -> v != null)
                .toList();
        assertTrue(values.contains(120_000), "默认值必须可选, 否则「恢复默认」后下拉框无从对应");
        for (int i = 1; i < values.size(); i++) {
            assertTrue(values.get(i) > values.get(i - 1), "档位必须严格升序: " + values);
        }
    }

    @Test
    @DisplayName("默认档只出现一次, 且标签标出「当前默认」")
    void marksDefaultTierOnce() {
        List<ContextLimitPreference.Option> options = preference(300_000).options(null);

        long hits = options.stream().filter(o -> o.label().contains("当前默认")).count();
        assertEquals(1, hits, "「当前默认」标记应恰好出现一次");
    }

    @Test
    @DisplayName("token 缩写口径与前端图例一致: 1.0M / 300.0K / 800")
    void formatsTokensLikeTheLegend() {
        assertEquals("1.0M", ContextLimitPreference.formatTokens(1_000_000));
        assertEquals("300.0K", ContextLimitPreference.formatTokens(300_000));
        assertEquals("32.0K", ContextLimitPreference.formatTokens(32_000));
        assertEquals("800", ContextLimitPreference.formatTokens(800));
    }

    @Test
    @DisplayName("配置被写坏(0/负数)时兜到下限, 不让分母变成 0")
    void guardsBrokenDeploymentValue() {
        assertEquals(ContextLimitPreference.MIN_LIMIT, preference(0).deploymentDefault());
        assertEquals(ContextLimitPreference.MIN_LIMIT, preference(-1).deploymentDefault());
    }

    @Test
    @DisplayName("模型声明了窗口就用模型窗口 —— 换模型即换分母, 与用户设置无关")
    void modelWindowWins() {
        ModelRegistry registry = new ModelRegistry();
        registry.registerMaxInputTokens("qwen-max-chat", 1_048_576);
        ContextLimitPreference pref = preference(300_000, registry);

        ContextLimitPreference.Resolution res = pref.resolve(null, "qwen-max-chat");

        assertEquals(1_048_576, res.limit());
        assertEquals(ContextLimitPreference.Source.MODEL, res.source());
        assertEquals(1_048_576, res.modelWindow());
        // 只要数字的调用方(编排层/占用接口)必须和视图同源
        assertEquals(1_048_576, pref.effectiveLimit(null, "qwen-max-chat"));
    }

    @Test
    @DisplayName("模型没声明窗口(自定义模型 / 未填 max-input-tokens)时回落到部署默认")
    void undeclaredModelFallsBackToDeployment() {
        ContextLimitPreference pref = preference(300_000, new ModelRegistry());

        ContextLimitPreference.Resolution res = pref.resolve(null, "custom:1a2b3c4d");

        assertEquals(300_000, res.limit());
        assertEquals(ContextLimitPreference.Source.DEPLOYMENT, res.source());
        assertNull(res.modelWindow(), "没声明时不能凭空造一个窗口值");
    }

    @Test
    @DisplayName("模型有窗口时首项变成「跟随模型」, 不再是「跟随默认」")
    void firstOptionFollowsModelWindow() {
        List<ContextLimitPreference.Option> options = preference(300_000).options(1_048_576);

        assertNull(options.get(0).value());
        assertTrue(options.get(0).label().contains("跟随模型"), options.get(0).label());
        assertTrue(options.get(0).label().contains("1.0M"), options.get(0).label());
        // 模型驱动时"当前默认"已经不是部署默认, 不能再打这个标记(否则等于告诉用户点首项会回到 30 万)
        assertEquals(0, options.stream().filter(o -> o.label().contains("当前默认")).count());
    }

    @Test
    @DisplayName("用户设过就以用户为准(可覆盖模型窗口), 且仍回传模型窗口供界面撤销")
    void userChoiceOverridesModelWindow() {
        ModelRegistry registry = new ModelRegistry();
        registry.registerMaxInputTokens("qwen-max-chat", 1_048_576);
        UserRepository repository = Mockito.mock(UserRepository.class);
        UserEntity user = new UserEntity();
        user.setContextTokenLimit(128_000);
        Mockito.when(repository.findById("u1")).thenReturn(Optional.of(user));
        ContextLimitPreference pref = new ContextLimitPreference(repository, registry, props(300_000));

        ContextLimitPreference.Resolution res = pref.resolve("u1", "qwen-max-chat");

        assertEquals(128_000, res.limit(), "手动改过的值不能被模型值顶掉 —— 「要能修改」");
        assertEquals(ContextLimitPreference.Source.USER, res.source());
        assertEquals(1_048_576, res.modelWindow(), "模型窗口仍要回传, 界面才能显示「跟随模型（1.0M）」让用户撤回");
    }
}

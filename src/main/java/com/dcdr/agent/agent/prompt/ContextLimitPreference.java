package com.dcdr.agent.agent.prompt;

import com.dcdr.agent.config.AgentProperties;
import com.dcdr.agent.entity.UserEntity;
import com.dcdr.agent.model.registry.ModelRegistry;
import com.dcdr.agent.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * 「上下文长度」的取值解析 (V3.4, 2026-11 改为模型层级) —— 本类<b>独占</b>这套语义。
 *
 * <p><b>为什么是模型层级而不是用户层级</b>: 窗口大小是<b>模型属性</b> —— 同一个用户换一个模型,
 * 窗口就从 128K 变成 1M。早先做成用户级设置(users.context_token_limit)时, 用户得自己记住
 * "我此刻用的是多大的模型"再手动切档, 忘了切就会看到错的百分比: 小窗口模型按 30 万算永远 3%
 * 不告警, 大窗口模型又天天告警。对照 CodeBuddy 的口径: 上下文长度写在 models.json 每个模型条目的
 * {@code maxInputTokens} 上, 没有用户级/会话级的长度设置项。
 *
 * <p><b>优先级</b>: ① 用户显式设过 → 以他为准(可以覆盖模型窗口 —— 有人就是想在小窗口模型上
 * 标一个更紧的预算, 或在大窗口模型上故意按小值来估); ② 没设过 → 模型声明的
 * {@code max-input-tokens}; ③ 模型也没声明(自定义模型常见) → 部署默认
 * ({@code agent.memory.context-token-limit})。
 *
 * <p><b>但用户设置永远"可撤销"</b>: 界面首项是「跟随模型（窗口值）」, 选回去就清掉个人设置、
 * 重新跟着模型走 —— 否则用户一旦手改过, 换了模型还停在旧数字上, 又回到"用户得自己记住窗口"的老问题。
 *
 * <p><b>范围校验放在这里而不是各处调用点</b>: 上限是分母, 取 0 会让百分比变成 Infinity/NaN,
 * 取 1 则任何会话都是 100%。这类值一旦进库, 后面每个读它的地方都得各自防一遍。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ContextLimitPreference {

    /**
     * 下限 8000。
     * <p>原来是 2000, 但那个量级是<b>有害</b>而非仅仅无用: 摘要策略的触发点会随窗口收敛
     * (×0.6 → 1200), 而"摘要 + 最近 keep-recent 条原文"本身就能超过这个数, 于是每一轮都会
     * 判超预算并调一次模型压缩 —— 用户设了个小窗口, 换来的是每轮多一次付费调用。
     * 8000 仍小于主流小窗口(32K), 但已经容得下系统提示词 + 工具定义 + 几轮对话。
     */
    public static final int MIN_LIMIT = 8_000;
    /** 上限 200 万: 覆盖当前最大窗口(1M)并留余量; 再大只可能是误输入 */
    public static final int MAX_LIMIT = 2_000_000;

    /**
     * 可选档位(token)。
     * <p>
     * <b>为什么是档位而不是自由输入</b>(V3.4 修正): 这个值是<b>分母</b>, 填错不会报错、只会让整个
     * 面板持续显示错的比例 —— 填 1 就是永远 100%, 填 30000000 就是永远 0%。而它对用户来说本来就是
     * "我这个模型的窗口有多大", 答案只可能是有限几个值(主流窗口 32K / 128K / 200K / 300K / 1M)。
     * 给档位等于把"填错"这条路径直接删掉, 也免得界面上出现 299999 这种没人想要的数字。
     * <p>
     * 部署默认值不在这里 —— 它随 {@code agent.memory.context-token-limit} 变化, 由
     * {@link #options()} 动态并入。
     */
    public static final int[] PRESET_LADDER = {32_000, 128_000, 200_000, 300_000, 1_000_000};

    /** 生效上限的来源 —— 界面据此决定"跟随模型, 不可改"还是"回到档位下拉" */
    public enum Source { MODEL, USER, DEPLOYMENT }

    /** 一次解析的结果: 生效值 + 是谁定的 + 模型声明值 + 用户设置值(后两者可为 null) */
    public record Resolution(int limit, Source source, Integer modelWindow, Integer userValue) {}

    private final UserRepository userRepository;
    private final ModelRegistry modelRegistry;
    private final AgentProperties properties;

    /** 部署默认值(用户未设置时生效, 同时是界面上"恢复默认"的目标值) */
    public int deploymentDefault() {
        int configured = properties.getMemory().getContextTokenLimit();
        // 配置本身也可能被写坏(0/负数), 这里兜住: 分母不能是 0
        return configured >= MIN_LIMIT ? configured : MIN_LIMIT;
    }

    /**
     * 可选的档位清单(供界面下拉使用) —— 标签由后端给, 前端不再自己拼"多少 K / 什么档"。
     * <p>
     * 第一项是「跟随模型 / 跟随默认」（value=null, 即清除个人设置）, 其后是升序档位。
     * 部署默认值一定会出现在列表里 —— 否则用户点了「恢复默认」之后, 下拉框里没有与当前生效值
     * 对应的项, 会显示成空白。
     *
     * @param modelWindow 当前模型声明的窗口; null/&lt;=0 表示该模型没声明(首项标签回落到部署默认)
     * @return 不可变列表, 首项 value 为 {@code null}
     */
    public List<Option> options(Integer modelWindow) {
        int def = deploymentDefault();
        boolean modelDriven = modelWindow != null && modelWindow > 0;
        TreeSet<Integer> ladder = new TreeSet<>();
        for (int v : PRESET_LADDER) {
            if (v >= MIN_LIMIT && v <= MAX_LIMIT) ladder.add(v);
        }
        ladder.add(def);

        List<Option> out = new ArrayList<>(ladder.size() + 1);
        // 首项 = "清掉个人设置"。模型有窗口时它回到模型值, 没窗口时回到部署默认 ——
        // 标签必须跟着变, 否则用户点"跟随默认（300.0K）"却发现变成 1M, 会以为设置失效了。
        out.add(new Option(null, modelDriven
                ? "跟随模型（" + formatTokens(modelWindow) + "）"
                : "跟随默认（" + formatTokens(def) + "）"));
        for (int v : ladder) {
            String label = formatTokens(v) + " · " + tierOf(v)
                    + (v == def && !modelDriven ? "（当前默认）" : "");
            out.add(new Option(v, label));
        }
        return List.copyOf(out);
    }

    /** 档位项: {@code value=null} 表示跟随部署默认 */
    public record Option(Integer value, String label) {}

    /** token 数的展示缩写(与前端图例同口径): 1.0M / 300.0K / 800 */
    public static String formatTokens(int tokens) {
        if (tokens >= 1_000_000) return String.format(Locale.ROOT, "%.1fM", tokens / 1_000_000.0);
        if (tokens >= 1_000) return String.format(Locale.ROOT, "%.1fK", tokens / 1_000.0);
        return String.valueOf(tokens);
    }

    /**
     * 档位人话。分界刻意与常见模型的窗口对齐(64K 以下算小窗口、200K 是主流大窗口、
     * 400K 以上只有长上下文机型), 让用户在下拉里能按"自己的模型属于哪一档"来选, 而不是背数字。
     */
    private static String tierOf(int tokens) {
        if (tokens <= 64_000) return "紧凑";
        if (tokens <= 200_000) return "标准";
        if (tokens <= 400_000) return "加强";
        return "超长";
    }

    /**
     * 用户自己的设置。
     *
     * @return 已设置的值; {@code null} = 未设置(跟随部署默认)或找不到用户
     */
    public Integer userChoice(String userId) {
        if (userId == null) return null;
        return userRepository.findById(userId)
                .map(UserEntity::getContextTokenLimit)
                .filter(v -> v >= MIN_LIMIT)
                .orElse(null);
    }

    /**
     * 解析本轮生效的上限(模型 → 用户 → 部署默认), 占用百分比与"接近上限"告警都以它为准。
     *
     * @param modelName 本轮实际使用的模型标识(模型配置的 name); 为 null/空时跳过模型层
     * <p>认证关闭({@code userId == null})时没有用户行可读, 落到部署默认值:
     * 这与记忆开关不同, 上下文占用是纯展示口径, 没有"同意"含义, 没必要因此失效。
     */
    public Resolution resolve(String userId, String modelName) {
        Integer window = modelRegistry.maxInputTokensOf(modelName);
        Integer choice = userChoice(userId);
        if (choice != null) {
            // 用户显式设过就以他为准(可覆盖模型窗口); window 仍回传, 界面才能显示"模型默认是多少、
            // 点哪一项恢复"。这里不做 min() 钳制: 这个数只是百分比的分母, 填大了不会让请求超窗,
            // 填小了也不会截断对话 —— 钳制反而制造"显示 1M、实际按 128K 算"的不一致。
            return new Resolution(choice, Source.USER, window, choice);
        }
        if (window != null && window > 0) {
            return new Resolution(window, Source.MODEL, window, null);
        }
        return new Resolution(deploymentDefault(), Source.DEPLOYMENT, null, null);
    }

    /**
     * 本轮实际生效的上限(只要数字时用这个)。
     *
     * @param modelName 本轮模型标识; null = 只按用户设置/部署默认解析(无模型上下文的场景)
     */
    public int effectiveLimit(String userId, String modelName) {
        return resolve(userId, modelName).limit();
    }

    /**
     * 记录用户设置。
     *
     * @param limit {@code null} = 恢复默认(清除个人设置, 重新跟随部署配置)
     * @throws IllegalArgumentException 取值越界(由 Controller 转 400)
     */
    @Transactional
    public void update(String userId, Integer limit) {
        if (userId == null) {
            // 认证关闭模式: 没有用户行可写。静默忽略而不是报错 —— 界面上这个输入框本就该禁用的
            log.warn("总上下文设置: 无登录用户, 忽略设置请求 limit={}", limit);
            return;
        }
        if (limit != null && (limit < MIN_LIMIT || limit > MAX_LIMIT)) {
            throw new IllegalArgumentException(
                    String.format("总上下文需在 %d ~ %d 之间", MIN_LIMIT, MAX_LIMIT));
        }
        UserEntity user = userRepository.findById(userId).orElse(null);
        if (user == null) {
            // token 指向已删除用户: 静默跳过, 不因此让请求失败
            log.warn("总上下文设置: 用户不存在, 忽略设置请求 userId={}", userId);
            return;
        }
        user.setContextTokenLimit(limit);
        user.setUpdatedAt(LocalDateTime.now());
        userRepository.save(user);
        log.info("总上下文设置: user={}, limit={}", userId, limit == null ? "跟随默认" : limit);
    }
}

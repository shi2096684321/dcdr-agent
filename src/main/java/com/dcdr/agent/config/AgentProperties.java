package com.dcdr.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Agent 核心配置属性绑定
 */
@Data
@ConfigurationProperties(prefix = "agent")
public class AgentProperties {

    private String name;

    private MemoryConfig memory = new MemoryConfig();
    private StorageConfig storage = new StorageConfig();
    private ModelsConfig models = new ModelsConfig();
    private ToolsConfig tools = new ToolsConfig();

    @Data
    public static class MemoryConfig {
        /** 滑动窗口条数上限; <=0 表示不限制(默认), 上下文交给 token 预算控制 */
        private int maxMessages = 0;
        private String storage = "memory";
        /** 估算上下文 token 上限, 达到 warn-ratio 比例时提示用户开启新对话 */
        private int contextTokenLimit = 8000;
        /** 触发提示的阈值比例(0~1) */
        private double contextWarnRatio = 0.8;

        /**
         * 上下文策略(V3.4): {@code summary}(摘要压缩, 默认) | {@code sliding-window}(只保留最近若干条)。
         * <p>
         * <b>为什么默认改成摘要</b>: 滑动窗口一过阈值就把最早的对话直接丢掉, 模型"忘事"是断崖式的 ——
         * 丢了就永远不知道, 用户只能靠新开会话规避。摘要压缩把旧对话压成一段可复述的事实
         * (用户目标、已定方案、未完成事项), 同样的 token 预算下能留下多得多的信息。
         * <p>
         * 保留 {@code sliding-window} 作为可选项: 它的优点是零成本零延迟(不额外调模型),
         * 在"上下文预算很紧、且历史确实不重要"的场景仍然更合适。
         */
        private String strategy = "summary";

        /** 摘要压缩策略的参数(仅 strategy=summary 时生效) */
        private CompactionConfig compaction = new CompactionConfig();

        /** LLM 自动抽取记忆 (V3.1 P1), 默认关闭 */
        private AutoExtractConfig autoExtract = new AutoExtractConfig();
    }

    /**
     * 摘要压缩参数(V3.4)。
     * <p>
     * 触发口径用 <b>token 数</b>而不是消息条数: 条数无法表达"这些内容有多占地方" ——
     * 20 条寒暄和 20 条带代码的长回答, 代价差一个数量级。
     */
    @Data
    public static class CompactionConfig {
        /**
         * 触发压缩的判定口径: 占<b>本轮生效窗口</b>的比例。
         * <p>
         * <b>为什么不用固定 token 预算</b>: 固定预算对大窗口等于"过早压缩" ——
         * 1M 窗口下 4.8% 就压一次, 代价是频繁的同步模型调用(卡在首字节之前)、
         * 前缀缓存全断、摘要被反复合并成"摘要的摘要"。主流实现按窗口比例(50%~90%),
         * 大窗口本就该多记住一些。
         * <p>
         * 取值建议 0.5~0.9: 余量留给"本轮提问 + 回答 + 工具回灌 + 估算误差"。
         * 默认 0.7 —— 200K 窗口约在 140K 触发, 32K 窗口约在 22K 触发。
         */
        private double triggerRatio = 0.7;

        /**
         * 成本闸门(可选): 触发阈值不超过该 token 数; {@code <=0} 表示不设上限。
         * <p>
         * 给"必须控住单轮输入成本"的部署用 —— 设 60000 后, 1M 窗口也会在 60K 就压缩,
         * 等价于把预算拉回来, 但不会像旧口径那样在小窗口上失效(阈值仍受窗口比例约束)。
         * 注意它压掉的是"记住更多"的收益, 不是安全性: 安全性由 triggerRatio 的上限保证。
         */
        private int maxTriggerTokens = 0;

        /**
         * 窗口未知({@code contextLimit <= 0})时的兜底阈值。
         * <p>
         * V4.0 起<b>不再是主判据</b>: 主判据是 {@link #triggerRatio}。只有在拿不到模型窗口
         * (自定义模型未声明 max-input-tokens、用户也没设)时才会用到这个绝对预算。
         */
        private int triggerTokens = 24000;

        /** 压缩时保留原文的最近消息条数(非 system)。太小会把"刚才说的"也摘要掉, 太大会让压缩无效 */
        private int keepRecent = 6;

        /** 摘要正文长度上限(字符)。摘要本身也在上下文里, 不设上限等于换一种方式膨胀 */
        private int summaryMaxChars = 4000;

        /** 摘要用模型(留空 = 系统默认对话模型)。建议配低成本模型 —— 它是周期性调用 */
        private String model;

        /** 单次摘要调用的超时(秒)。超时即降级为滑动窗口, 不让对话跟着卡住 */
        private int timeoutSeconds = 30;
    }

    /**
     * LLM 自动抽取长期记忆 (V3.1 P1) —— 参考 CodeBuddy 的记忆设计:
     * 它同样是一个「可全局关闭的开关」+ 「AI 自动识别并保存」, 且由 AI 自己管理记忆。
     * <p>
     * <b>为什么默认关闭</b>: ①它每隔若干轮就要发起一次真实模型调用, 是<b>持续性费用</b>;
     * ②在此之前记忆全部由用户亲手写下, "AI 自己往里写"是质变 —— 应当由部署方显式开启
     * (与 {@code agent.tools.result.summary} 同一口径, 那个也是默认关闭)。
     * <p>
     * <b>关闭时的影响仅限于"不再自动抽取"</b>: 手动增删改、召回注入、过期归档、命中统计
     * 一律照常; 也不会影响已经抽出来的记忆。
     */
    @Data
    public static class AutoExtractConfig {
        /** 默认关闭: 见类注释 */
        private boolean enabled = false;
        /**
         * 能力开启后, <b>未表态用户</b>的默认是否生效 —— 即"该能力默认给谁用"。
         * <p>
         * {@code true}(默认) = 跟随部署开启, 用户可在记忆页自行关闭
         * (与 CodeBuddy 的"AI 自动识别并保存 + 可全局关闭"一致);
         * {@code false} = 用户必须自己在记忆页开启(opt-in), 适合同意口径更严的部署。
         * <p>
         * <b>为什么默认 true</b>: 若默认 false, 那么部署方把 {@link #isEnabled()} 设为 true
         * 之后什么都不会发生 —— 一个显式开关被另一个开关的默认值悄悄抵消, 排查起来很费解。
         * 用户级开关应当是<b>新增的一层控制</b>, 而不是顺手改变已配好的行为。
         * <p>
         * 之所以做成配置而不是写死: "要不要对用户默认开启"是产品判断, 随部署方的合规口径而异,
         * 在代码里定死的话改一次就要发一次版。
         */
        private boolean userDefault = true;
        /** 抽取用模型 (留空 = 系统默认对话模型)。建议配低成本模型 —— 它是周期性调用 */
        private String model;
        /**
         * 每多少轮抽取一次 (按会话累计消息数估算)。
         * <p>不以"会话结束"触发: 对话是流式的, 没有可靠的"结束"事件 —— 用户随时可能再说一句,
         * 靠超时或断连判定会话结束, 反而会漏掉最能沉淀记忆的那批长对话。
         */
        private int everyNTurns = 4;
        /**
         * 单次抽取最多写入几条(ADD/UPDATE/DELETE 合计)。
         * <p>注入是每轮的常驻成本, 一次灌进十条会把背景预算吃光, 让后面真正重要的记忆挤不进来。
         */
        private int maxPerRun = 2;
        /**
         * 新增前与现有记忆的相似度阈值(0~1): 达到即视为重复, 跳过并记日志;
         * &lt;= 0 表示不查重。
         * <p>取值比召回的 {@code HIT_THRESHOLD}(0.5) 高 —— 召回漏判只是少注入一条,
         * 这里误判会让"该记的东西记不下来", 宁可放过, 不可错杀。
         */
        private double dedupeThreshold = 0.6;
    }

    @Data
    public static class StorageConfig {
        private String baseDir = "./data";
        private String imageDir = "./data/images";
        private String videoDir = "./data/videos";
        private String uploadDir = "./data/uploads";
    }

    @Data
    public static class ModelsConfig {

        /**
         * 内置兜底主密钥 —— <b>公开可知, 仅供占位</b>。
         * <p>提为常量而不是留在 {@code ApiKeyCipher} 里: {@code SecretGuard} 要按它判定"是否仍是默认值"。
         */
        public static final String DEFAULT_API_KEY_SECRET = "dcdr-agent-model-api-key-secret-default";

        /**
         * 默认对话模型: 必须是内置模型清单(agent-models.yml)里的 name。
         * <p>刻意不在代码里给默认值 —— 模型名属于部署配置, 写死会让"换默认模型"变成改代码发版;
         * 未配置时由 ModelRegistry 回退到第一个已注册对话模型(见 ModelAutoConfiguration)。
         */
        private String defaultChat;

        /**
         * 用户自定义模型 apiKey 的 AES 加密主密钥(>=16 字节)。
         * <p>用环境变量 MODEL_API_KEY_SECRET 注入; 缺省/为空会被 {@code SecretGuard} 拒绝启动 ——
         * 加密主密钥公开可知时, 拿到库里的密文就能解出用户真实的 Key。
         */
        private String apiKeySecret;

        /**
         * 是否允许使用内置兜底主密钥(默认否)。
         * <p>同上: 只应在"本机开发、库里没有真实用户 Key"时打开。
         */
        private boolean allowDefaultKeySecret = false;
        private List<ModelConfig> chat = new ArrayList<>();
        private List<ModelConfig> image = new ArrayList<>();
        private List<ModelConfig> video = new ArrayList<>();
        /** 语音模型 (STT/TTS), V1.1 新增 */
        private List<ModelConfig> audio = new ArrayList<>();
    }

    @Data
    public static class ModelConfig {
        private String name;
        private boolean enabled = true;
        private String provider;
        /** 实现引擎: langchain4j=框架内核(默认, 适配任意 OpenAI 兼容端点) | manual=手写 WebClient 实现(回退选项) */
        private String engine = "langchain4j";
        private String apiKey;
        /** 主 base-url: langchain4j 引擎使用(版本段如 /v1 由它携带, 框架在其后追加资源路径) */
        private String baseUrl;
        /** 手写引擎专用 base-url(可选): 仅当两种引擎端点本质不同时配置, 如 qwen 生图
         *  (manual=DashScope 原生根地址 / langchain4j=compatible-mode); 缺省回退 base-url */
        private String manualBaseUrl;
        /** 鉴权头格式: bearer(默认, 即 "Bearer <key>") 或 raw(即 "<key>", 部分中转平台用) */
        private String authScheme = "bearer";
        private String model;
        /** 语音合成(TTS)专用模型名(可选, 默认同 model): 同一端点 STT/TTS 型号不同时配置(如 whisper-1 / tts-1) */
        private String ttsModel;
        /** 图生视频专用模型名(可选, 默认同 model), 如万相 wan2.7-i2v 系列 */
        private String modelI2v;
        private Double temperature;
        private Integer maxTokens;
        /**
         * 上下文窗口(输入 token 上限)。<b>只用于展示与预算估算</b>: 不参与请求参数, 也不做截断依据
         * (截断走 {@code agent.memory.context-token-limit} 那套预算)。
         * <p>为什么要有: 模型下拉里看不到"这个模型能吃多少", 只能撞到超限报错再倒推;
         * 而"是不是该换个更大的模型"恰恰要先看这个数。
         * <p>留空 = 未核实, 前端不显示。各厂商标注口径不一(有的按 token、有的按字符、有的只给"页"),
         * 没把握时宁可空着 —— 写错的值比没有的值更容易误导。
         */
        private Integer maxInputTokens;
        /** 思考强度默认档(如 low/medium/xhigh, 空=不干预走模型默认)。
         *  取值必须落在 {@link #thinkingEfforts} 的集合里, 否则请求期会被忽略。
         *  请求里显式带了 thinkingEffort 时以请求为准 —— 这里只是"没选档"时的兜底。 */
        private String thinkingEffort;
        /** 该模型可调的思考档位(不同厂商/型号取值不同: Qwen3.8 为 low/medium/xhigh, OpenAI o 系为 low/medium/high)。
         *  不填=按厂商默认; 显式配 {@code []}=该模型不能调档(前端置灰)。
         *  这是"按模型来"的真值源, 前端模型列表照它渲染刻度。 */
        private List<String> thinkingEfforts;
        private String size;
        private List<String> capabilities = new ArrayList<>();
    }

    /**
     * V3.1 F-47 工具相关配置。
     * <p>
     * <b>为什么挂在 {@code agent.tools.*} 而不是既有的 {@code agent-tools.*}</b>:
     * {@code agent-tools.*}({@link ToolsProperties}) 承载的是「各内置工具自己的设置」
     * (天气 Key、沙箱开关、输出上限), 而这里的「结果回灌治理」是<b>编排层行为</b>
     * (由 AgentOrchestrator 对所有工具统一施加), 与 {@code agent.memory.*} 同层更贴切。
     */
    @Data
    public static class ToolsConfig {
        private ResultConfig result = new ResultConfig();
    }

    /**
     * 工具结果体积治理(F-47): 回灌模型 / 下发前端 / 落库三处共用的压缩口径。
     *
     * <p>下面的默认值与 {@code application.yml} 的 {@code agent.tools.result} 保持一致,
     * 口径来源见该段注释(对齐 Claude Code / Codex / Gemini CLI 的单条 10k~25k token 区间)。
     * 三档阈值须满足 {@code max-length < summary.threshold < spill.threshold},
     * 否则压缩链(落盘 → 摘要 → 硬截断)的中间档永远不触发。
     */
    @Data
    public static class ResultConfig {
        /** 单条工具结果字符上限(超出保留头 70% + 尾 30%) */
        private int maxLength = 20000;
        /** 单条 token 预算(0 = 不限); 与 max-length 同时生效取更紧者。中文 1 字符 ≈ 1 token */
        private int maxTokenBudget = 10000;
        /** 超限时保留尾部的比例(0~0.5); 0 = 退回纯头截断 */
        private double keepTailRatio = 0.3;
        /** 落库到 messages.sources 时单个来源正文的字符上限 */
        private int sourceContentMaxLength = 4000;
        /** 回灌窗口内工具结果的 token 总量预算(0 = 不限) */
        private int windowTokenBudget = 30000;
        /** 窗口预算触顶后, 本轮单条结果的字符上限 */
        private int windowFloorLength = 2000;
        private SummaryConfig summary = new SummaryConfig();
        private SpillConfig spill = new SpillConfig();
        private MicrocompactConfig microcompact = new MicrocompactConfig();
    }

    /**
     * 旧工具结果微压缩(F-47.6)。
     *
     * <p><b>补的是什么缺口</b>: {@code window-token-budget} 只在"历史工具结果总量超预算"时
     * <b>收紧本轮新结果</b>, 但<b>从不释放旧结果</b>。于是多轮工具循环里一旦历史占满 6000 token,
     * 之后每一轮的新结果都被压到 {@code window-floor-length}(800 字符) —— 模型看到的信息
     * 会随着轮次推进越来越少, 而日志上一切正常(压缩成功、没有报错)。
     *
     * <p>清理只针对<b>可重新获取</b>的只读工具(检索 / 读取 / 列表)。带副作用的工具
     * (生图、文件写入、沙箱执行)一律不动: 它们的结果重放也不可复现, 清掉就真丢了。
     */
    @Data
    public static class MicrocompactConfig {
        /** 默认开启: 这是纯收益的一次性释放, 不产生模型调用, 也不改变任何业务数据 */
        private boolean enabled = true;
        /** 保留最近多少条工具结果不清; 更早的清成一行占位文本 */
        private int keepRecent = 6;

        /**
         * 清理策略(V3.4)。
         * <ul>
         *   <li>{@code cache-first}(默认): 只在「前缀缓存已确定过期」时才清理 —— 即会话空闲超过
         *       {@link #cacheTtlSeconds} 后的第一轮。理由: 每清一条旧工具结果, 该位置之后的全部
         *       前缀缓存立即作废(改写的是历史中段), 省下的 token 会以缓存费 + 首字延迟的形式还回去。
         *       缓存窗口内改为依赖已有的「落盘 + tool_result_read」路径保前缀 —— 落盘是"结果产出时"
         *       就只回灌摘要 + 路径, 不触碰历史, 因此不产生任何缓存失效。</li>
         *   <li>{@code compact-first}: 保持旧行为, 每轮都清(上下文最省, 缓存最伤)。</li>
         * </ul>
         */
        private String strategy = "cache-first";

        /**
         * 前缀缓存的 TTL(秒), 各家默认不同(OpenAI 约 5~10 分钟, DeepSeek 约数小时但按块过期)。
         * <p>取保守值: 空闲超过它即认为"缓存大概率已过期", 此时清理不再额外损失缓存。
         * 只影响 {@code cache-first} 的判定, 不改变清理本身的任何参数。
         */
        private int cacheTtlSeconds = 300;
    }

    /** LLM 摘要降级(F-47.4): 超阈值时先摘要再回灌, 失败回退硬截断 */
    @Data
    public static class SummaryConfig {
        /** 默认关闭: 摘要是一次真实模型调用, 会产生费用与延迟, 由 yml 显式开启 */
        private boolean enabled = false;
        /** 超过该字符数(且未达落盘阈值)时触发摘要; 须大于 max-length 且低于 spill.threshold */
        private int threshold = 24000;
        /** 摘要用模型(留空 = 系统默认对话模型) */
        private String model;
    }

    /** 超长结果落盘 + 分页读取(F-47.5) */
    @Data
    public static class SpillConfig {        private boolean enabled = true;
        /** 超过该字符数则全文落盘, 回灌只给"路径 + 规模 + 前 N 行" */
        private int threshold = 32768;
        /** 落盘根目录(相对工作目录; 建议置于 bind mount 的 data 下, 容器重建不丢) */
        private String dir = "./data/tool-results";
        /** 落盘提示里附带的前几行预览 */
        private int headLines = 30;
        /** 分页读取的默认行数 */
        private int pageSize = 200;
        /** 分页读取的单次行数上限 */
        private int maxPageSize = 1000;
        /** 落盘文件保留天数(0 = 不清理) */
        private int retainDays = 7;
    }
}

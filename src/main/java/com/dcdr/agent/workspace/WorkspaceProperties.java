package com.dcdr.agent.workspace;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 工作区配置(V3.3 F-49)。
 * <p>
 * <b>为什么用 {@code agent.workspace} 而不是 {@code agent-tools.workspace}</b>:
 * 工作区同时被两类消费者使用 —— 工具层(读写删)与 API 层(CRUD/浏览器/绑定会话)。
 * 拆到两个前缀下会让"同一个功能的开关"散落两处, 改配置时容易只改一半,
 * 因此统一收敛到 {@code agent.workspace}。
 * <p>
 * <b>{@link #enabled} 默认 false</b>: 本功能能读用户整台机器的文件, 属于高危能力,
 * 必须由部署方显式开启, 不能因为"引入了这段代码"就自动生效。
 */
@Data
@ConfigurationProperties(prefix = "agent.workspace")
public class WorkspaceProperties {

    /** 功能总开关; 关闭时三个工具不注册、API 返回 503 */
    private boolean enabled = false;

    /**
     * 是否本机运行形态。
     * <p>
     * true: 用户选的目录就是运行机器的真实目录(一期唯一支持的形态)。
     * false: 容器/服务器部署 —— 用户选的其实是服务器的盘, 语义错位, 功能整体禁用。
     */
    private boolean localMode = true;

    /**
     * 是否开放目录枚举接口(仅 admin), 供前端「打开磁盘选目录」的面板使用。
     * <p>
     * 默认开启, 理由是 {@link #localMode} 已经保证了"服务跑在用户自己电脑上" ——
     * 那时枚举目录等于让他自己看自己的盘, 没有新增暴露面; 而关掉它, 用户就只能手打绝对路径,
     * 一个字符错了就得重来。服务器部署形态由 {@code localMode=false} 整体兜住。
     * <p>
     * 需要收紧(例如把本机服务临时暴露到局域网)时置 false, 前端自动回退为手输路径。
     */
    private boolean browseEnabled = true;

    /**
     * 是否允许「在文件夹中打开」—— 让后端启动本机文件管理器打开产物所在目录。
     * <p>
     * 默认开启, 理由与 {@link #browseEnabled} 相同: {@link #localMode} 已经保证服务跑在用户
     * 自己电脑上, 此时打开目录等于让他自己看自己的盘, 没有新增暴露面。
     * <p>
     * <b>与目录枚举的区别</b>: 这个动作会启动一个宿主 GUI 进程, 而且只打开<b>目录</b>、
     * 不打开文件本身(产物可能是 .exe/.bat, 直接打开等于代用户执行程序)。
     * 把本机服务临时暴露到局域网时置 false。
     */
    private boolean revealEnabled = true;

    // ===== 读写限额 =====

    /** 单文件读取上限(字节), 超过直接拒绝 */
    private long maxFileSize = 2L * 1024 * 1024;

    /** 单次写入内容上限(字节) */
    private long maxWriteBytes = 1L * 1024 * 1024;

    /**
     * 单次回灌给模型的字符上限。
     * <p>
     * <b>2026-11 由 8000 上调到 20000</b>: 8000 字符约等于 200 行 Java —— 一个 600 行的 Service
     * 要分 4 次读, 而每次 `workspace_read` 都是一整轮模型调用。真实开发场景下"读不完"直接变成
     * "很慢", 且模型在只看过半个类的情况下改代码, 出错率明显更高。
     * <p>
     * 新值对齐 {@code agent.tools.result.max-length}(20000): 读取上限不应该比压缩上限还小,
     * 否则每次都白拿一道截断。英文/代码 20000 字符约 5k~6k token, 在
     * {@code max-token-budget}(10000) 之内; 中文密集的文件仍由 token 预算兜底。
     */
    private int maxReadChars = 20000;

    /**
     * {@code workspace_read} 未指定 limit 时默认返回的行数。
     * <p>与 {@link #maxReadChars} 联动: 行数只是"最多几行", 真正卡住体积的是字符预算。
     */
    private int readDefaultLimit = 400;

    /**
     * {@code workspace_read} 单次可请求的行数上限。
     * <p>模型自己传更大的 limit 也按此值执行 —— 防止它用一个大数字绕过字符预算。
     */
    private int readMaxLimit = 2000;

    /**
     * 工作区内 PDF 读取工具的配置, 见 {@link PdfReadConfig}。
     * <p>工具本身随工作区一起注册, 只有"扫描版走 OCR"这一步默认关闭。
     */
    private PdfReadConfig pdfRead = new PdfReadConfig();

    /** 单次目录遍历条目上限, 超出早停 */
    private int maxEntries = 5000;

    /**
     * 搜索命中行前后附带的上下文行数(0 = 只回命中行本身)。
     * <p>
     * <b>为什么要有上下文</b>: 只回 {@code 文件:行号: 该行} 时, 模型没法判断这一行属于哪个方法、
     * 上下文是什么, 结果是"搜到了还得把整个文件读一遍"—— 一次搜索变成一次全文件读取,
     * 省下的 token 又还回去了。给几行上下文后, "哪里用了 X""这个接口谁调的"这类问题
     * 往往直接就可以回答, 不需要再读文件。
     */
    private int searchContextLines = 3;

    /** 模型可请求的上下文行数上限(传更大的值按此执行, 防止一次搜索吃掉整个预算) */
    private int searchMaxContextLines = 10;

    /**
     * 单次批量读取的文件数上限。
     * <p>批量读省的是"往返次数"(每次工具调用都是一整轮模型请求), 不是上下文体积 ——
     * 总量仍受 {@link #maxReadChars} 约束。上限设得太高只会让每个文件分到的额度都不够用。
     */
    private int maxBatchReadFiles = 10;

    /** 搜索时向下遍历的最大层数(再深的仓库属于知识库场景, 不该走实时扫描) */
    private int maxDepth = 12;

    // ===== 产物导出(V4.0 批 5) =====

    /**
     * 单文件下载上限(字节)。
     * <p>
     * <b>与 {@link #maxFileSize}(预览 2MB)分开</b>: 预览要把正文塞进响应的 JSON 里, 2MB 已经到顶;
     * 下载是原样流式输出, 不占服务端内存, 50MB 覆盖得了设计稿、中型压缩包与短音频。
     * 再大的文件应该直接从磁盘取 —— 这时候浏览器下载也不比拷文件方便。
     */
    private long maxDownloadFileSize = 50L * 1024 * 1024;

    /**
     * 单次打包的原始字节上限。
     * <p>
     * 临时 zip 落盘, 实际占用约为原始体积(已压缩素材)到 1/3(纯文本)。500MB 在本地生成是秒级,
     * 又能覆盖"一次交付一个中等项目"的量级; 再往上就该用外置磁盘而不是浏览器下载。
     */
    private long maxExportBytes = 500L * 1024 * 1024;

    /**
     * 单次打包的条目上限。
     * <p>
     * 与 {@code WorkspaceArtifactService.MAX_ITEMS}(200) 保持一致: 产物列表最多展示 200 行,
     * 界面上选不出更大的集合 —— 上限比列表大只会让"UI 上不可能"的请求在别处通过。
     */
    private int maxExportEntries = 200;

    /** 单次删除文件数上限 */
    private int maxDeleteFiles = 100;

    /** 读取超时(秒), 防网络盘挂死 */
    private int readTimeoutSeconds = 5;

    /** 目录遍历时默认忽略的子目录名 */
    private List<String> defaultIgnore = List.of(
            "node_modules", ".git", "target", "dist", "build", ".idea", "__pycache__", ".venv",
            // trashLocation=workspace 时的回收区: 不能让模型看见自己的垃圾桶
            ".workspace-trash");

    // ===== 回收区 =====

    /**
     * 回收区位置。
     * <p>
     * {@code app-data}(默认): 放应用数据目录, 不污染用户仓库 —— 用户的 {@code git status} 保持干净。
     * {@code workspace}: 放工作区根下, 同卷 move 是 O(1), 但仓库里会多一个目录, 需要 .gitignore。
     */
    private String trashLocation = "app-data";

    /** {@code trashLocation=workspace} 时使用的目录名 */
    private String trashDir = ".workspace-trash";

    /** 应用数据目录(回收区与变更日志的默认落点) */
    private String dataDir = "./data";

    /** 回收区保留天数, 到期后由清理任务真删 */
    private int trashRetentionDays = 30;

    /**
     * 是否释放"已撤回 / 已失败"操作占用的快照。
     * <p>
     * <b>默认 false</b>, 因为默认行为是"日志里出现过的 sha 一律保留" —— 保守, 但代价是
     * 保留天数形同虚设(每条改动都带 beforeSha, 于是没有任何 blob 会过期)。
     * <p>
     * 打开后: {@code reverted}(已回滚过, 再撤会被跳过) 与 {@code failed}(当时没改文件)
     * 这两类记录不再保护其快照, 回收区才会真正按 {@link #trashRetentionDays} 收缩。
     * <b>风险</b>: 若将来引入"撤回的撤回"或按轮次重算, 需要它时快照可能已被清掉。
     * 建议先在测试库观察一段时间再开启。
     */
    private boolean releaseRevertedSnapshots = false;

    // ===== 敏感路径 =====

    /**
     * 禁止读取的路径模式。
     * <p>匹配规则见 {@link WorkspacePathResolver}: 含 {@code /} 按路径前缀, {@code *.x} 按后缀,
     * 其余按"任一路径段相等"(大小写不敏感)。
     */
    private List<String> denyRead = List.of(
            ".ssh", ".aws", ".gnupg", ".env", "id_rsa", ".pem", ".p12", ".p8",
            ".keystore", ".npmrc", ".pypirc", ".kdbx", "credentials",
            // 回收区本身: trashLocation=workspace 时它就在工作区里, 读它等于把"已删除"的内容再暴露一遍,
            // 删它则直接破坏可撤回性。默认 app-data 位置时这条规则不会命中, 留着无害。
            ".workspace-trash");

    /** 在 {@link #denyRead} 基础上追加禁止写入的路径(.git 内部结构写坏会导致仓库损坏) */
    private List<String> denyWrite = List.of(".git/objects", ".git/refs", ".git/HEAD", ".git/config");

    /** 在 {@link #denyRead} 基础上追加禁止删除的路径 */
    private List<String> denyDelete = List.of(".git");

    /** 空间内命令执行(V4.0), 见 {@link ExecConfig} */
    private ExecConfig exec = new ExecConfig();

    /** 产物显式声明(V4.0 产物落盘), 见 {@link ArtifactRegistryConfig} */
    private ArtifactRegistryConfig artifactRegistry = new ArtifactRegistryConfig();

    /**
     * 工作区内 PDF 读取({@code workspace_pdf_read})配置。
     * <p>
     * 文字版 PDF 的抽取免费且无副作用, 所以工具随工作区一起开放; 真正需要闸门的是扫描版 OCR。
     */
    @Data
    public static class PdfReadConfig {

        /**
         * 是否允许扫描版 PDF 逐页走 OCR, 默认 false。
         * <p>
         * <b>为什么默认关</b>: OCR 每页调一次 qwen3.5-ocr, 会产生真实费用; 打开后仍受
         * {@code agent.rag.ocr.enabled} 总闸约束(未开时只能用文本层)。关掉时扫描版明确报错,
         * 行为可退回, 不会悄悄多出一笔账单。
         */
        private boolean ocrEnabled = false;

        /**
         * PDF 单文件大小上限, 对齐知识库单文档上限(20MB)。
         * <p>
         * 不复用 {@link #maxFileSize}(2MB): 那是 workspace_read 把正文塞进工具结果的限额,
         * 真实 PDF 很少小于 2MB, 用同一个值等于工具形同虚设。
         */
        private long maxFileSize = 20L * 1024 * 1024;
    }

    /**
     * 产物显式声明配置。
     * <p>
     * <b>为什么默认 false</b>: 它改变的是"产物列表从哪来"这一对外行为 —— 打开后历史会话的产物卡
     * 会因为"从未声明过"而变空, 属于用户可感知的语义切换, 必须由部署方显式选择。
     * 关闭时: 交付工具不注册、列表回退 journal 推导、不写表。
     */
    @Data
    public static class ArtifactRegistryConfig {

        /** 总闸: false 时工具不注册, 产物列表走旧的 added && active 判据 */
        private boolean enabled = false;

        /**
         * 单次声明上限。
         * <p>
         * 20 是"一次任务真正会交付的文件数"的经验上限: 再多用户也不看, 而模型一次报几十个
         * 往往是把目录树原样贴出来。超过时整批拒绝并提示数量, 不静默截断。
         */
        private int maxFilesPerCall = 20;
    }

    /**
     * 空间内命令执行配置(V4.0)。
     * <p>
     * <b>为什么单独一层开关</b>: 文件读写的后果有回收区兜底(可撤回), 命令没有 ——
     * 删库、发请求、改 git 历史都救不回来。所以它必须是**部署级总闸 + 空间级开关 + 档位**三层叠加,
     * 而不是"打开工作区就顺带能用"。
     * <p>
     * <b>默认全关</b>: 升级不会让任何存量空间获得命令能力, 要部署方与用户各开一次。
     * <p>
     * <b>宿主后端不是沙箱</b>: 工作目录锁定 + 黑名单 + 超时 + 审计只能降低误伤概率,
     * 命令里写绝对路径、起子进程、访问网络都不在覆盖范围内。
     * <p>
     * 强隔离走 {@link #backend} = {@code container}(V4.0 批 5④): 命令跑在容器里、空间根 bind mount
     * 到同一路径、网络默认关闭。<b>但它不替代审批门</b> —— 容器降低的是"误伤宿主"的风险,
     * 不是"命令做错事"的风险。也不要在宿主后端上把规则越堆越厚当成隔离。
     */
    @Data
    public static class ExecConfig {

        /** 部署级总闸: false 时命令工具不注册, 任何空间都开不了 */
        private boolean enabled = false;

        /**
         * 执行前是否必须先经用户确认(V4.0 批 2 审批门, A 形态)。
         * <p>
         * <b>默认 true, 且建议一直保持</b>: 黑名单只能拦已知的坏命令({@code rm -rf} 可以写成
         * {@code find -delete}), 只有"问人"能覆盖未知。关掉它等于把命令执行退回批 1 的体验版 ——
         * 那时只能对信任的目录用。
         * <p>
         * 关闭后: 命令直接执行(仍受黑名单/超时/审计约束), 不再出确认卡片。
         */
        private boolean requireApproval = true;

        /** 单条命令默认超时(秒) */
        private int timeoutSeconds = 60;

        /** 单条命令超时上限(秒): 模型传更大的值也只按此值执行 */
        private int maxTimeoutSeconds = 300;

        /** 单条命令长度上限(字符) */
        private int maxCommandChars = 2000;

        /** 回灌给模型的输出字符上限(超出后保留头尾) */
        private int maxOutputChars = 8000;

        /**
         * 输出截断时保留尾部的比例(0~0.5)。
         * <p>与 {@code agent.tools.result.keep-tail-ratio} 同口径: 报错结论常在末尾,
         * 只留头部会让模型看到一堆进度条却看不到失败原因。
         */
        private double keepTailRatio = 0.3;

        /** 子进程输出编码; 留空 = 按平台自动检测(Windows 中文系统通常是 GBK), 检测错时在此显式指定 */
        private String charset = "";

        /**
         * 是否把命令输出留存到 {@code exec_outputs}(V4.0 批 2)。
         * <p>默认开: "三天后还想查那次构建的报错原文"是真实需求, 而回灌给模型的那份只有 8000 字符。
         * 关掉后行为等于批 1(只有消息里的截断输出)。
         */
        private boolean persistOutput = true;

        /** 留存正文的字符上限(比回灌给模型的 8000 更大; 头 20% + 尾 80%) */
        private int maxSavedChars = 65536;

        /** 留存保留天数; 0 / 负数表示不清理 */
        private int outputRetentionDays = 30;

        /**
         * 额外禁止的命令片段(小写、子串匹配), 叠加在代码内的结构化黑名单之上。
         * <p>结构化规则覆盖 {@code rm -rf} / {@code del /s} / {@code git push --force} 这类已知形态;
         * 这一列留给部署方追加自己环境里"绝对不许跑"的命令。
         */
        private List<String> denyPatterns = List.of();

        /**
         * 执行后端(V4.0 批 5④): {@code host} / {@code auto} / {@code container}。
         * <p>
         * <b>默认 host</b>: 升级不能让所有人的执行环境突然变成"需要 Docker" ——
         * 桌面形态下容器方案本来就不成立(见 {@link ContainerConfig})。
         * <ul>
         *   <li>{@code host}: 宿主进程, 行为与批 4 完全一致;</li>
         *   <li>{@code auto}: 探测到容器就用容器(禁网 + 挂载空间根), 探测失败退回宿主,
         *       <b>并在工具结果首行写明"宿主执行（容器不可用）"</b>;</li>
         *   <li>{@code container}: 只准容器。不可用直接报错 —— 显式要求强隔离却悄悄跑在宿主上,
         *       是这一项最不能接受的失败方式。</li>
         * </ul>
         * <p>
         * <b>无论选哪个, 审批门都不取消</b>: 容器降低的是"误伤宿主"的风险, 不是"命令做错事"的风险。
         */
        private String backend = "host";

        /** 容器后端配置(仅 backend=auto/container 时生效) */
        private ContainerConfig container = new ContainerConfig();
    }

    /**
     * 容器级命令沙箱(V4.0 批 5④)。
     * <p>
     * <b>挂载方式: bind mount 到容器内同一路径, 不复制。</b> 三个理由:
     * ① 复制进/出会让 {@code npm install} / 增量编译每次全量拷贝;
     * ② 产物由容器直接写回宿主目录, 复制模式下超时崩溃就丢;
     * ③ cwd 两边一致, 报错里的路径不用心算前缀替换。
     * <p>
     * <b>为什么不再是"同路径"</b>: 原设计把空间根挂到同一字符串路径，这在 Linux 成立，在 Windows
     * 不可能 —— Docker 要求容器内 cwd 是 POSIX 绝对路径，{@code -w "E:\..."} 会被直接拒绝。
     * 而用户群是 Windows 桌面，那就等于这个能力没做。现在改为**固定挂载点 + 双向换算**：
     * 进容器时把宿主 cwd 换成 {@code mountTarget/相对路径}，出容器时把输出里的
     * {@code mountTarget} 前缀换回宿主路径（见 {@code SandboxPaths}）。
     * <p>代价是命令里写死的绝对路径在容器内不成立（提示词要求用相对路径），以及 Docker Desktop
     * 对 Windows 目录的 bind mount 有明显性能折损（{@code node_modules} 大的项目感知最强）。
     * <p>
     * <b>部署前提</b>: opensandbox-server 的 {@code sandbox.toml} 里 {@code [storage] allowed_host_paths}
     * 默认是空(拒绝一切宿主挂载), 用它做容器后端必须放行空间根所在目录, 否则创建沙箱即被拒。
     */
    @Data
    public static class ContainerConfig {

        /**
         * 沙箱镜像, 需自带 git / node / python / build-essential。
         * <p>默认值对应 {@code sandbox/tools/Dockerfile} 构建出的镜像; 换镜像时工具链要自己保证,
         * 否则命令会在"找不到 npm"这一步失败, 而用户会以为是沙箱坏了。
         */
        private String image = "dcdr-agent-sandbox-tools:1";

        /** CPU 限额。构建/测试比 code_interpreter 吃得多, 故默认 2 而不是 1 */
        private String cpus = "2";

        /** 内存限额 */
        private String memory = "2Gi";

        /**
         * 是否允许容器出网, <b>默认 false</b>。
         * <p>
         * 关掉时 {@code npm install} / {@code mvn} 拉依赖会失败 —— 这是有意的取舍:
         * 默认开网等于把"命令能做的事"从"改本空间"扩大到"访问任意地址"。
         * 需要装依赖的部署显式打开, 并在部署文档里接受这个风险。
         */
        private boolean networkEnabled = false;

        /** 等待沙箱就绪(镜像拉取 + 容器启动 + execd 健康检查)的超时(秒) */
        private int readyTimeoutSeconds = 60;

        /**
         * 沙箱存活超时在命令超时之上加的余量(秒)。
         * <p>它是最后一道兜底: JVM 崩了、网络断了、{@code kill()} 没发出去时, 服务端到点自己收掉容器。
         * 上限受 opensandbox-server 的 {@code max_sandbox_timeout_seconds} 约束(默认 600)。
         */
        private int lifetimeMarginSeconds = 120;

        /** 容器后端并发上限: 每个沙箱是一个容器, 不设闸会让一次对话把宿主内存打满 */
        private int maxConcurrent = 2;

        /** 探测 opensandbox-server 可达性的超时(秒); 探测在主链路里, 不能等太久 */
        private int probeTimeoutSeconds = 2;

        /**
         * 空间根在容器内的挂载点（V4.0 批 5④）。
         * <p>固定值而不是"宿主同路径"：Windows 上不存在能同名的路径（见类注释）。
         * Linux 上用它同样成立，只是输出里的路径会经过一次回写 —— 统一口径比按平台分叉更好维护。
         * <p>必须是绝对路径；末尾斜杠会被归一掉。
         */
        private String mountTarget = "/workspace";
    }
}

package com.dcdr.agent.tool.workspace;

import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.workspace.ExecApprovalGate;
import com.dcdr.agent.workspace.ExecApprovalHolder;
import com.dcdr.agent.workspace.WorkspaceAccess;
import com.dcdr.agent.workspace.WorkspaceContextResolver;
import com.dcdr.agent.workspace.WorkspaceExecService;
import com.dcdr.agent.workspace.WorkspaceProperties;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 空间内命令执行工具(V4.0 第 7 节) —— Agent 模式的"能验证"闭环。
 * <p>
 * <b>为什么必须有它</b>: 没有命令能力, 工作模式只能改文件、不能验证, "改 → 跑 → 看报错 → 再改"
 * 这条 Agent 的核心闭环不成立。也不能用 {@code code_interpreter} 兼任 —— 它不挂载数据目录、禁网,
 * 而构建恰恰要读项目文件、拉依赖。
 * <p>
 * <b>默认不注册</b>: 两个条件同时满足才有这个工具 —— 部署级 {@code agent.workspace.enabled}
 * 与 {@code agent.workspace.exec.enabled}。空间级开关与档位由注入期过滤
 * ({@code ToolRegistry})与执行期再校({@link WorkspaceExecService})共同保证。
 * <p>
 * <b>描述不写死"一定会执行"</b>(见 {@code docs/24} 第 15.4 节): 批 2 会加审批门,
 * 描述若断言"立刻执行", 加了审批后模型会以为能绕过确认。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"agent.workspace.enabled", "agent.workspace.exec.enabled"}, havingValue = "true")
public class WorkspaceExecTool extends AbstractWorkspaceTool {

    /** 名字的真值源在 workspace 包(ToolRegistry 不能反向 import 工具类) */
    public static final String NAME = WorkspaceAccess.EXEC_TOOL_NAME;

    private final WorkspaceContextResolver contextResolver;
    private final WorkspaceExecService execService;
    /** 审批开关(部署级)在这里读: 工具侧决定"要不要先问人", 服务侧只做凭证复核 */
    private final WorkspaceProperties properties;

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "在当前空间根目录内执行一条命令, 返回退出码与输出(标准输出与错误合并)。"
                + "适合跑构建、测试、git 状态查询、脚本与包管理命令。"
                + "工作目录固定为该空间的根目录, 不能指定其它目录; 输出过长时保留头尾并提示截断。"
                + "命令可能在该空间的容器沙箱里执行: 容器内工作目录是挂载后的空间根, "
                + "输出里的容器路径会被换算回宿主路径再给你; "
                + "请用相对路径(如 `npm run build`), 不要写死 E:\\ 或 /home 这类绝对路径 —— 容器里不存在它们。"
                + "注意: 命令造成的改动(含生成的文件)不进改动记录、**无法撤回**, 与 workspace_write 等文件工具不同; "
                + "需要可撤回的文件修改请用 workspace_* 工具。是否放行由系统授权与安全规则决定。"
                + "空间开启「执行前确认」时, 本条命令会先请用户批准再执行; 定时任务/工作流等自动链路无人可确认, 因而不会执行命令。";
    }

    @Override
    public JsonObjectSchema getParameters() {
        return JsonObjectSchema.builder()
                .addProperty("command", JsonStringSchema.builder()
                        .description("要执行的命令原文, 如 `npm run build`、`git status --short`; 不要自己再套 cmd /c 或 powershell -Command")
                        .build())
                .addProperty("timeoutSeconds", JsonIntegerSchema.builder()
                        .description("超时秒数, 默认 60, 上限 300; 安装依赖这类慢命令可调大")
                        .build())
                .required(List.of("command"))
                .build();
    }

    @Override
    public boolean supportsStreaming() {
        return true;
    }

    @Override
    public boolean untrustedOutput() {
        // 命令输出可能来自仓库里的脚本、依赖的日志、README 拼接 —— 与文件内容同一类不可信输入
        return true;
    }

    @Override
    public String execute(Map<String, Object> params) {
        return run(() -> {
            WorkspaceEntity workspace = contextResolver.current();
            String command = getString(params, "command");
            Integer timeout = params.get("timeoutSeconds") == null ? null : (int) getDouble(params, "timeoutSeconds");

            // V4.0 批 2 审批门: 先问人, 再执行。判定放在工具侧而不是编排层,
            // 是因为"这条命令要不要问"依赖命令原文与 cwd, 只有在这里才拿得到。
            // 两级开关同时打开才问: 部署方可能只在个别目录允许关闭确认, 空间级让用户自己决定。
            boolean needApproval = ExecApprovalGate.requiresApproval(
                    properties.getExec().isRequireApproval(),
                    !Boolean.FALSE.equals(workspace.getExecRequireApproval()));
            if (needApproval && command != null && !command.isBlank()) {
                String hash = ExecApprovalGate.hash(command, workspace.getRootPath());
                if (ExecApprovalHolder.denied(hash)) {
                    return ExecApprovalGate.deniedResult(command.strip());
                }
                if (!ExecApprovalHolder.approved(hash)) {
                    int timeoutSeconds = timeout == null ? properties.getExec().getTimeoutSeconds() : timeout;
                    return ExecApprovalGate.neededResult(command.strip(), hash, workspace.getRootPath(), timeoutSeconds);
                }
            }

            WorkspaceExecService.ExecResult result = execService.execute(workspace, command, timeout);
            // 文案的真值源在执行体旁(见 WorkspaceExecService#renderResult): 审批恢复路径也用它
            return WorkspaceExecService.renderResult(command, result);
        });
    }
}

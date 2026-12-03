package com.dcdr.agent.tool.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceArtifactEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.workspace.ArtifactRegistryService;
import com.dcdr.agent.workspace.WorkspaceContextResolver;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 把交付物显式交给用户(V4.0 产物落盘)。
 * <p>
 * <b>它不写文件</b>: 文件已经由 {@code workspace_write} 落在工作区里, 这里只回答"哪些算交付"。
 * 因此它归在 READ 档 —— 登记动作不改变磁盘, 只需要能读工作区做校验。
 * <p>
 * <b>边界不在提示词里</b>: 描述只负责引导模型"只声明新生成的交付文件", 真正拦越界的是
 * {@link ArtifactRegistryService} 经 {@code WorkspacePathResolver} 做的校验。模型不调它,
 * 最坏结果是产物卡为空; 模型乱调, 也不会把工作区外的文件带出来。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "agent.workspace.artifact-registry.enabled", havingValue = "true")
public class ArtifactPresentTool extends AbstractWorkspaceTool {

    public static final String NAME = "present_files";

    /** 前端识别"这一批是交付声明"的标记; 不复用 workspace-op, 否则会被当成可撤回操作 */
    public static final String MARKER = "[workspace-artifact:";

    private final WorkspaceContextResolver contextResolver;
    private final ArtifactRegistryService registryService;

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "任务完成后, 把本次真正要交付给用户的文件声明出来(会出现在产物卡里, 可预览/下载)。"
                + "只声明这次新生成、用户要拿走的文件; 不要声明只是读过或改过的文件, "
                + "也不要在没有产出时硬造文件。可一次声明多个。" + PATH_NOTE;
    }

    @Override
    public JsonObjectSchema getParameters() {
        return JsonObjectSchema.builder()
                .addProperty("files", JsonArraySchema.builder()
                        .items(JsonStringSchema.builder()
                                .description("工作区内的相对路径, 如 report.md").build())
                        .description("要交付的文件路径数组; 一次最多 20 个, 超限整批拒绝").build())
                .addProperty("explanation", JsonStringSchema.builder()
                        .description("可选: 一句话说明这些文件是什么(最多 512 字)").build())
                .required(List.of("files"))
                .build();
    }

    @Override
    public boolean supportsStreaming() {
        return false;
    }

    @Override
    public String execute(Map<String, Object> params) {
        return run(() -> {
            WorkspaceEntity workspace = contextResolver.current();
            String sessionId = contextResolver.currentSessionId();
            List<WorkspaceArtifactEntity> saved = registryService.present(
                    workspace, sessionId, resolveFiles(params), getString(params, "explanation"));
            return render(saved);
        });
    }

    /** 只接受字符串数组; 单值也兼容(模型偶尔传 "a.md" 而不是 ["a.md"]) */
    private static List<String> resolveFiles(Map<String, Object> params) {
        Object raw = params.get("files");
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item == null) continue;
                if (item instanceof Map<?, ?>) {
                    throw new BusinessException(400,
                            "files 只接受字符串数组(如 [\"report.md\"]), 不接受对象数组");
                }
                String path = item.toString().strip();
                if (!path.isEmpty()) out.add(path);
            }
        } else if (raw instanceof String single && !single.isBlank()) {
            out.add(single.strip());
        }
        return out;
    }

    private static String render(List<WorkspaceArtifactEntity> saved) {
        StringBuilder sb = new StringBuilder("已交付 ").append(saved.size()).append(" 个文件:\n");
        for (WorkspaceArtifactEntity item : saved) {
            sb.append("- ").append(item.getPath()).append(" (").append(size(item.getBytes())).append(")\n");
        }
        String explanation = saved.isEmpty() ? null : saved.get(0).getExplanation();
        if (explanation != null && !explanation.isBlank()) {
            sb.append("说明: ").append(explanation).append('\n');
        }
        sb.append(MARKER).append(saved.size()).append(']');
        return sb.toString();
    }

    private static String size(long bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
        }
        return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
    }
}

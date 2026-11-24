package com.dcdr.agent.tool.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.workspace.WorkspaceContextResolver;
import com.dcdr.agent.workspace.WorkspaceFileService;
import com.dcdr.agent.workspace.WorkspaceProperties;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 按行读取工作区内的文本文件(V3.3 F-49)。
 * <p>
 * 分页仍然强制, 但预算按"一次能看完一个类"来定: 默认 {@code read-default-limit} 行、
 * 单次回灌字符上限 {@code max-read-chars}(默认 20000)。限额全部来自
 * {@link com.dcdr.agent.workspace.WorkspaceProperties}, 不在工具类里另写一份 ——
 * 描述里硬编码的数字迟早会和实际生效的值漂移, 模型照描述传参就会莫名其妙被截断。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "agent.workspace.enabled", havingValue = "true")
public class WorkspaceReadTool extends AbstractWorkspaceTool {

    public static final String NAME = "workspace_read";

    private final WorkspaceContextResolver contextResolver;
    private final WorkspaceFileService fileService;
    private final WorkspaceProperties properties;

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        int chars = properties.getMaxReadChars();
        // 每行加上"  1234→ "前缀后, 代码平均约 30 字符/行 —— 只用于给模型一个量级感
        int approxLines = Math.max(1, chars / 30);
        return "读取工作区内的文本文件, 按行分页返回(带行号, 可直接用于定位修改)。"
                + "必须提供 path 或 paths 之一。"
                + "单文件用 path; 需要一次看多个相关文件时用 paths(最多 "
                + properties.getMaxBatchReadFiles() + " 个), 把 N 次往返压成 1 次 —— "
                + "每次工具调用都是一整轮模型请求, 所以\"要读好几个文件\"时务必用 paths 一次给全。"
                + "一次最多回灌 " + chars + " 字符(约 " + approxLines + " 行); 默认读 "
                + properties.getReadDefaultLimit() + " 行, limit 上限 " + properties.getReadMaxLimit() + "。"
                + "注意 paths 省的是往返次数、不是体积: 多个大文件仍会被截断, 那时用 path + offset 翻页。"
                + "需要整文件时优先一次把 limit 给足, 不要分多次小页读。"
                + "内容超长时结果末尾会提示剩余行数与继续用的 offset; 截断点会落在空行或代码块结束处。"
                + "二进制文件与超过 " + (properties.getMaxFileSize() / 1024 / 1024) + "MB 的文件会被拒绝, "
                + "请改用 workspace_search 定位。" + PATH_NOTE;
    }

    @Override
    public JsonObjectSchema getParameters() {
        return JsonObjectSchema.builder()
                .addProperty("path", JsonStringSchema.builder()
                        .description("要读取的文件相对路径(与 paths 二选一)").build())
                .addProperty("paths", JsonArraySchema.builder()
                        .items(JsonStringSchema.builder().description("文件相对路径").build())
                        .description("一次读取多个文件(整文件), 与 path 二选一, 最多 "
                                + properties.getMaxBatchReadFiles() + " 个。"
                                + "适合\"要同时看这几个类\"的场景; 单个大文件仍用 path + offset 翻页。"
                                + "offset/limit 对本参数不生效").build())
                .addProperty("offset", JsonIntegerSchema.builder()
                        .description("起始行号, 从 1 开始, 默认 1(仅 path 生效)").build())
                .addProperty("limit", JsonIntegerSchema.builder()
                        .description("本次读取行数, 默认 " + properties.getReadDefaultLimit()
                                + ", 上限 " + properties.getReadMaxLimit() + "(仅 path 生效)").build())
                .build();
    }

    @Override
    public boolean supportsStreaming() {
        return true;
    }

    @Override
    public boolean untrustedOutput() {
        // 读出来的可能是 README、issue 模板、别人留下的注释 —— 都可能藏着写给模型看的指令
        return true;
    }

    @Override
    public String execute(Map<String, Object> params) {
        return run(() -> {
            WorkspaceEntity ws = contextResolver.current();
            String path = getString(params, "path");
            List<String> paths = resolvePaths(params);
            boolean hasPath = path != null && !path.isBlank();
            if (hasPath && !paths.isEmpty()) {
                // 两个都给时猜哪个都会猜错: 明确拒绝, 让模型按 schema 重来
                throw new BusinessException(400, "path 与 paths 只能二选一: "
                        + "读单个文件用 path, 读多个文件用 paths");
            }
            if (!hasPath && paths.isEmpty()) {
                throw new BusinessException(400, "请提供 path(单个文件)或 paths(多个文件)");
            }
            if (!paths.isEmpty()) {
                return fileService.readMany(ws, paths, null, null);
            }
            Integer offset = params.get("offset") == null ? null : (int) getDouble(params, "offset");
            Integer limit = params.get("limit") == null ? null : (int) getDouble(params, "limit");
            return fileService.read(ws, path, offset, limit);
        });
    }

    /** 解析 paths 参数: 只接受字符串数组(去空、去重、保序); 单值也兼容 */
    private static List<String> resolvePaths(Map<String, Object> params) {
        Object raw = params.get("paths");
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o == null) continue;
                if (o instanceof Map<?, ?>) {
                    // 模型有时会传 [{path:...}]。静默取 path 字段会让 offset 一起被忽略, 不如直接说清楚
                    throw new BusinessException(400,
                            "paths 只接受字符串数组(如 [\"src/A.java\",\"src/B.java\"]); "
                                    + "需要指定行区间请用 path + offset/limit 单独读");
                }
                String p = o.toString().strip();
                if (!p.isEmpty() && !out.contains(p)) out.add(p);
            }
        } else if (raw instanceof String s && !s.isBlank()) {
            out.add(s.strip());
        }
        return out;
    }
}

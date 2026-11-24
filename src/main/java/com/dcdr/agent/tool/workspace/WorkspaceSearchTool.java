package com.dcdr.agent.tool.workspace;

import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.workspace.WorkspaceContextResolver;
import com.dcdr.agent.workspace.WorkspaceFileService;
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
 * 按内容搜索工作区(V3.3 F-49)。
 * <p>
 * <b>命中带上下文行</b>: 只回 {@code 文件:行号: 该行} 时, 模型无法判断这一行属于哪个方法,
 * 唯一能做的就是把整个文件读一遍 —— 搜索反而变成读取, 省下的 token 又还回去了。
 * 带几行上下文后, "哪里用了 X"这类问题多数可以直接回答。
 * <p>
 * 命中过多时提前终止并提示缩小范围 —— 否则模型会拿到几百行匹配, 既费 token 又什么都没看懂。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "agent.workspace.enabled", havingValue = "true")
public class WorkspaceSearchTool extends AbstractWorkspaceTool {

    public static final String NAME = "workspace_search";

    private final WorkspaceContextResolver contextResolver;
    private final WorkspaceFileService fileService;
    private final WorkspaceProperties properties;

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "在工作区内按正则搜索文件内容, 返回命中行及其上下文(带行号, 命中行以 `>` 标记)。"
                + "默认前后各带 " + properties.getSearchContextLines() + " 行上下文 —— "
                + "\"哪里用了 X\"\"谁调了这个接口\"这类问题通常看上下文就能回答, 不必再读整个文件。"
                + "确实要看完整实现时才用 workspace_read(offset 直接用这里的行号)。"
                + "命中过多时会提前终止并提示, 此时请缩小 pattern 或用 path/glob 限定范围。"
                + "glob 可按文件名过滤, 如 *.java。" + PATH_NOTE;
    }

    @Override
    public JsonObjectSchema getParameters() {
        return JsonObjectSchema.builder()
                .addProperty("pattern", JsonStringSchema.builder()
                        .description("正则表达式, 如 RedisTemplate|StringRedisTemplate").build())
                .addProperty("path", JsonStringSchema.builder()
                        .description("搜索起点目录的相对路径, 不传表示根目录").build())
                .addProperty("glob", JsonStringSchema.builder()
                        .description("文件名通配过滤, 如 *.java 或 *.md").build())
                .addProperty("contextLines", JsonIntegerSchema.builder()
                        .description("命中行前后各带几行上下文; 默认 " + properties.getSearchContextLines()
                                + ", 上限 " + properties.getSearchMaxContextLines() + "; 传 0 只看命中行").build())
                .required(List.of("pattern"))
                .build();
    }

    @Override
    public boolean supportsStreaming() {
        return true;
    }

    @Override
    public boolean untrustedOutput() {
        // 命中的是文件里的片段(含上下文行), 与 workspace_read 同源
        return true;
    }

    @Override
    public String execute(Map<String, Object> params) {
        return run(() -> {
            WorkspaceEntity ws = contextResolver.current();
            Integer contextLines = params.get("contextLines") == null
                    ? null : (int) getDouble(params, "contextLines");
            return fileService.search(ws, getString(params, "pattern"),
                    getString(params, "path"), getString(params, "glob"), contextLines);
        });
    }
}

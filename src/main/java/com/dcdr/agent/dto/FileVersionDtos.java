package com.dcdr.agent.dto;

import com.dcdr.agent.workspace.TextDiff;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 文件版本历史(version-inspect)的响应 DTO(V1)。
 *
 * <p>版本 = journal 里该路径的一条带 path 的 Entry; 同一 opId 的多条(递归删除)合并为一个版本项。
 * 内容一律以 afterSha 定位, 不把文件正文塞进列表 —— 列表一次可能十几项, 每项几 MB 会撑爆响应。
 */
public final class FileVersionDtos {

    private FileVersionDtos() {
    }

    @Schema(description = "一个版本项")
    public record VersionItem(
            @Schema(description = "操作 ID, 对应 journal 的 op") String opId,
            @Schema(description = "journal 写入时刻 ISO-8601") String ts,
            @Schema(description = "操作类型: CREATE / MODIFY / EDIT / DELETE / ...") String type,
            @Schema(description = "改后内容 sha; DELETE 时为 null") String afterSha,
            @Schema(description = "快照是否仍在回收区; false 时不能看该版内容") boolean contentAvailable,
            @Schema(description = "是否为最后一条成功记录对应的版本") boolean isCurrent,
            @Schema(description = "产生该版本的对话轮次(用户消息 id); 找不到为 null") String messageId,
            @Schema(description = "该轮在会话内的序号; 找不到为 0") int messageSeq,
            @Schema(description = "该轮用户提问摘要(前 40 字); 找不到为 null") String messagePreview
    ) {
    }

    @Schema(description = "版本列表; selectedDiff 只在带 version 参数时有值")
    public record VersionList(
            @Schema(description = "相对路径") String path,
            @Schema(description = "按 seq 升序的版本项") List<VersionItem> items,
            @Schema(description = "所选版本相对上一版的 diff; 内容不可用时为 null") TextDiff.Result selectedDiff,
            @Schema(description = "所选版本的 opId; 未指定时为 null") String selectedOpId
    ) {
    }
}

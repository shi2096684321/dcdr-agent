package com.dcdr.agent.workspace;

import com.dcdr.agent.entity.WorkspaceEntity;

/**
 * 会话视角的空间能力快照(V4.0)。
 * <p>
 * 两个值必须<b>同源解析</b>: 工具注入按 {@link #access()} 与 {@link #execEnabled()} 决定给不给
 * 文件与命令工具, 提示词按同一份值决定写"能跑命令"还是"不能跑命令"。分开各查一次库,
 * 迟早出现"提示说能跑、工具没注入"—— 那是同一张页面上自相矛盾的两个声音。
 * <p>
 * 未绑定空间时返回 {@link #NONE}(档位 null), 不用 {@code null} 表示: 调用方三处都要取值,
 * 每处都写判空的话漏一处就是 NPE, 而这里 null 的语义(没有空间)是明确且可枚举的。
 *
 * @param access      授权档位; 未绑定空间时为 {@code null}
 * @param execEnabled 空间是否打开命令执行(与档位正交: 开了也必须 {@code access >= WRITE} 才成立)
 */
public record WorkspaceCapability(WorkspaceAccess access, boolean execEnabled) {

    /** 未绑定空间(对话会话或工作会话的准备态) */
    public static final WorkspaceCapability NONE = new WorkspaceCapability(null, false);

    public static WorkspaceCapability of(WorkspaceEntity workspace) {
        if (workspace == null) return NONE;
        // 档位字段为脏(null)时按最小权限处理, 与 WorkspacePromptProvider 同口径
        WorkspaceAccess access = workspace.getAccessLevel() != null
                ? workspace.getAccessLevel() : WorkspaceAccess.READ;
        return new WorkspaceCapability(access, Boolean.TRUE.equals(workspace.getExecEnabled()));
    }

    public boolean bound() {
        return access != null;
    }

    /**
     * 命令能力是否成立: 空间开了开关 <b>且</b> 档位至少可写。
     * <p>READ + 命令 = 假的只读(命令能在目录里写任意文件), 所以档位这一条不能省。
     */
    public boolean execAllowed() {
        return execEnabled && access != null && access != WorkspaceAccess.READ;
    }
}

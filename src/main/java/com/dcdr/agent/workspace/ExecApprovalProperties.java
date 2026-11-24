package com.dcdr.agent.workspace;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 命令审批形态配置(V4.0 批 3)。
 * <p>
 * 键是 {@code agent.exec.approval-mode}(文档口径), 与批 1/2 的 {@code agent.workspace.exec.*}
 * 分开放: 那个前缀描述的是"命令怎么执行", 这个描述的是"审批走哪条通道", 两者的生命周期不同
 * —— 将来换掉命令执行实现, 审批形态的选择不该跟着搬。
 */
@Data
@ConfigurationProperties(prefix = "agent.exec")
public class ExecApprovalProperties {

    /** {@code inline}(默认, = 批 2) / {@code resume}(批 3 挂起续跑); 非法值按 inline */
    private String approvalMode = "inline";

    public ExecApprovalMode mode() {
        return ExecApprovalMode.parse(approvalMode);
    }
}

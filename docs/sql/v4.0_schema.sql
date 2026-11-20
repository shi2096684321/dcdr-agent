-- =============================================================================
-- V4.0 对话与工作模式：会话用途 + 空间级命令执行授权
-- 全部为增量 DDL，可重复执行；存量工作会话必须在加列后显式回填。
-- =============================================================================

ALTER TABLE sessions ADD COLUMN IF NOT EXISTS mode VARCHAR(16) NOT NULL DEFAULT 'chat';

-- ADD COLUMN 的 DEFAULT 会把存量行一并写成 chat；绑过工作区的会话必须恢复为 agent，
-- 否则升级后这些会话会突然失去文件能力。重复执行时只处理仍为 chat 的存量行。
UPDATE sessions SET mode = 'agent' WHERE workspace_id IS NOT NULL AND mode = 'chat';

COMMENT ON COLUMN sessions.mode IS
    '会话用途: chat=对话(零文件/零命令) / agent=工作(绑定空间后按档位与开关给能力); 创建后不可改';

-- 命令副作用不可由文件回收区撤回，因此独立于文件档位授权，且升级时默认全部关闭。
ALTER TABLE workspaces ADD COLUMN IF NOT EXISTS exec_enabled BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN workspaces.exec_enabled IS
    '是否允许模型在该目录内执行命令; 默认关闭。开启要求 access_level 至少为 WRITE —— 命令等效于写权限';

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

-- 批 2 审批门: 与 exec_enabled 正交的第二个开关(允不允许跑 / 跑之前问不问)。
-- 存量空间本来就没有命令能力, 这一列对它们没有实际影响; 默认 TRUE 让新开的命令一律先问人。
ALTER TABLE workspaces ADD COLUMN IF NOT EXISTS exec_require_approval BOOLEAN NOT NULL DEFAULT TRUE;

COMMENT ON COLUMN workspaces.exec_require_approval IS
    '执行命令前是否需用户确认; 默认 TRUE。关闭后命令直接执行(仍受黑名单/超时/审计约束), 只适合完全信任的目录';

-- =============================================================================
-- 批 2 任务清单: 会话级清单必须活过上下文压缩, 所以落库而不是塞在回复文本里。
-- 覆盖式写入: 每次 delete + insert 全量, 清单最多 20 条。
-- =============================================================================

CREATE TABLE IF NOT EXISTS todo_items (
    id          BIGSERIAL PRIMARY KEY,
    session_id  VARCHAR(64)  NOT NULL,
    item_order  INT          NOT NULL,
    text        VARCHAR(200) NOT NULL,
    status      VARCHAR(16)  NOT NULL,
    updated_at  TIMESTAMP    NOT NULL
);

-- 按会话取清单是唯一查询模式, 单列索引足够
CREATE INDEX IF NOT EXISTS idx_todo_session ON todo_items (session_id);

COMMENT ON TABLE todo_items IS 'V4.0 任务清单: 模型用 todo_write 整体覆盖, 前端渲染进度条';
COMMENT ON COLUMN todo_items.status IS 'pending / in_progress / done';

-- =============================================================================
-- 批 2 命令输出留存: 回灌给模型的只有 8000 字符, 用户三天后查报错原文要更完整的一份。
-- 正文按 max-saved-chars 截断(头 20% + 尾 80%), 保留期默认 30 天。
-- =============================================================================

CREATE TABLE IF NOT EXISTS exec_outputs (
    id           BIGSERIAL PRIMARY KEY,
    session_id   VARCHAR(64)   NOT NULL,
    workspace_id VARCHAR(64),
    command      VARCHAR(2000) NOT NULL,
    exit_code    INT           NOT NULL,
    timed_out    BOOLEAN       NOT NULL DEFAULT FALSE,
    truncated    BOOLEAN       NOT NULL DEFAULT FALSE,
    duration_ms  BIGINT        NOT NULL DEFAULT 0,
    output_text  TEXT,
    created_at   TIMESTAMP     NOT NULL
);

-- 列表按会话 + 时间倒序取, 一条复合索引够用
CREATE INDEX IF NOT EXISTS idx_exec_output_session ON exec_outputs (session_id, created_at DESC);

COMMENT ON TABLE exec_outputs IS 'V4.0 命令输出留存: 会话内可回看、可检索; 过期由清理任务删除';
COMMENT ON COLUMN exec_outputs.output_text IS '截断后的完整输出(头 20% + 尾 80%), 比回灌给模型的更长';

-- =============================================================================
-- 批 3 命令审批 B 形态: 挂起落库 → SSE 主动结束 → 用户允许后从落库点续跑。
-- 为什么必须落库: A 形态只能在同一个 SSE 里等答复, 而网关/浏览器 60s 级断流, "10 分钟后再点允许"
-- 是常态。落表之后"挂起"是状态而不是连接, 重启、刷新、换设备都能继续。
--
-- 状态机: pending → approved / denied → consumed; 执行被拒或失败落 failed。
-- 同一行只能被消费一次: 恢复前先做条件更新(status = 'pending'), 并发双击只有一个赢家。
-- =============================================================================

CREATE TABLE IF NOT EXISTS exec_approval_requests (
    id               BIGSERIAL PRIMARY KEY,
    session_id       VARCHAR(64)   NOT NULL,
    workspace_id     VARCHAR(64)   NOT NULL,
    tool_call_id     VARCHAR(64)   NOT NULL,
    command          VARCHAR(2000) NOT NULL,
    cwd              VARCHAR(1024) NOT NULL,
    command_hash     VARCHAR(32)   NOT NULL,
    timeout_seconds  INT           NOT NULL DEFAULT 60,
    status           VARCHAR(16)   NOT NULL,
    created_at       TIMESTAMP     NOT NULL,
    decided_at       TIMESTAMP,
    decided_by       VARCHAR(64),
    resume_round     INT,
    error            VARCHAR(1024)
);

-- 两个查询模式: "会话内待确认列表" 与 "按会话 + 工具调用找那一行"
CREATE INDEX IF NOT EXISTS idx_exec_approval_session_status ON exec_approval_requests (session_id, status);
CREATE INDEX IF NOT EXISTS idx_exec_approval_tool_call ON exec_approval_requests (session_id, tool_call_id);

COMMENT ON TABLE exec_approval_requests IS
    'V4.0 批 3 挂起中的命令审批: 存命令原文与 cwd, 恢复时按它们执行(不接受前端传入命令文本)';
COMMENT ON COLUMN exec_approval_requests.command_hash IS
    'sha256(命令原文 + cwd) 前 16 位; 恢复前重算比对, 库被改过就拒绝恢复';
COMMENT ON COLUMN exec_approval_requests.status IS
    'pending / approved / denied / consumed / failed; consumed = 决定已落地, 不可能再被执行一次';
COMMENT ON COLUMN exec_approval_requests.resume_round IS
    '留痕: 挂起发生在第几轮工具调用。恢复锚点是 (session_id, tool_call_id), 不依赖本列';

-- =============================================================================
-- 批 3 Plan 模式: planned(只出计划) → approved(按计划执行)。
-- 为什么不是 mode='plan': 批 1 的不变量是「会话用途创建后不可改」, 而确认计划后必须立刻能干活动手。
-- 计划态是 agent 会话的一个阶段, 不是第二种用途 —— 落地偏差已写进 docs/24 表 2 下方。
-- =============================================================================

ALTER TABLE sessions ADD COLUMN IF NOT EXISTS plan_state VARCHAR(16) NOT NULL DEFAULT 'none';

COMMENT ON COLUMN sessions.plan_state IS
    '计划态: none=未开计划 / planned=只出计划待确认(写/删/命令一律拒绝) / approved=已确认, 按计划执行';

ALTER TABLE sessions ADD COLUMN IF NOT EXISTS plan_text TEXT;

COMMENT ON COLUMN sessions.plan_text IS
    '用户确认过的计划正文(快照)。存快照而不是每轮读 todo_items: 清单会被执行过程改写, 必须固定"确认的是哪一版"';

-- =============================================================================
-- V4.1 对话消息完整性: 同一会话内 seq 必须唯一。
-- 为什么: seq 是"会话内序号", 截断历史靠 seq >= fromSeq, 重新生成靠 max(seq)+1。
-- 一旦同 seq 出现两行(并发写 / 删除静默失效后重写), 历史顺序与截断位置都会失真,
-- 而这种错位在接口测试里看不出来 —— 加唯一索引让它在写入那一刻就失败。
--
-- 上线顺序(重要): 先清存量重复, 再建索引, 否则建索引会直接失败。
--   查重:
--     SELECT session_id, seq, count(*) FROM messages
--      GROUP BY session_id, seq HAVING count(*) > 1;
--   清理(先备份, 保留 id 最小的一行):
--     CREATE TABLE IF NOT EXISTS messages_dup_backup AS
--       SELECT m.* FROM messages m
--        WHERE EXISTS (SELECT 1 FROM messages x
--                       WHERE x.session_id = m.session_id AND x.seq = m.seq AND x.id < m.id);
--     DELETE FROM messages m
--      WHERE EXISTS (SELECT 1 FROM messages x
--                     WHERE x.session_id = m.session_id AND x.seq = m.seq AND x.id < m.id);
-- 空回答(正文为空的 assistant)建议同批清掉, 它们是同一个问题的另一半:
--   SELECT session_id, seq FROM messages
--    WHERE role = 'assistant' AND coalesce(content, '') = '';
-- =============================================================================

CREATE UNIQUE INDEX IF NOT EXISTS uq_messages_session_seq ON messages(session_id, seq);

-- =============================================================================
-- 用户自定义模型的思考档位声明 (V4.0)
--   NULL   = 自动: 按 base-url 识别厂商口径(DashScope/OpenAI/DeepSeek 有档位, 其余为空)
--   'none' = 用户明确声明该模型不能调档(前端强度条置灰)
--   其余   = 逗号分隔的档位名, 如 'low,medium,xhigh'
-- 加列用 IF NOT EXISTS 保证脚本可重复执行; ddl-auto=update 也能补列, 但补不出 COMMENT。
-- =============================================================================
ALTER TABLE user_model_configs ADD COLUMN IF NOT EXISTS thinking_efforts VARCHAR(128);
COMMENT ON COLUMN user_model_configs.thinking_efforts IS '思考档位声明: NULL=按端点自动, none=不支持, 其余为逗号分隔档位名';

-- =============================================================================
-- 用户自定义模型类型 (V4.0)
--   CHAT  = 对话模型(OpenAI 兼容 /chat/completions), 存量数据的默认值
--   IMAGE = 图片模型(OpenAI 兼容 /images/generations)
--   VIDEO = 视频模型(kling / wan 协议, 见 provider 列)
-- i2v_model 仅 VIDEO + wan 有意义: 万相 t2v/i2v 是两个模型名, 不能靠改字符串推导; 空则沿用 model。
-- =============================================================================
ALTER TABLE user_model_configs ADD COLUMN IF NOT EXISTS model_type VARCHAR(16) NOT NULL DEFAULT 'CHAT';
COMMENT ON COLUMN user_model_configs.model_type IS '模型类型: CHAT=对话, IMAGE=图片, VIDEO=视频';
ALTER TABLE user_model_configs ADD COLUMN IF NOT EXISTS i2v_model VARCHAR(128);
COMMENT ON COLUMN user_model_configs.i2v_model IS '图生视频模型名(仅 wan 视频协议, 空则沿用 model)';

-- =============================================================================
-- 知识库默认向量化模型对齐 (V4.0)
-- 建表脚本(v2.0)里的默认值曾是 text-embedding-v3, 但 v3 不支持 1536 维,
-- 与 document_chunks.embedding VECTOR(1536) 及 application.yml 的 text-embedding-v4 冲突。
-- 只改列默认值, 不动存量行: 存量知识库的 embedding_model 由业务按需迁移。
-- ALTER COLUMN ... SET DEFAULT 可重复执行。
-- =============================================================================
ALTER TABLE knowledge_bases ALTER COLUMN embedding_model SET DEFAULT 'text-embedding-v4';

-- =============================================================================
-- Agent 产物声明 (V4.0 产物落盘)
--   一行 = 某会话把某文件显式声明为交付物; 文件内容仍在工作区原位, 不复制。
--   与 journal (改了什么) 是两条链路: 产物列表只读这张表, 改动面板只读 journal。
--   path_key 是归一化后的相对路径(反斜杠转 /、消解 .、去前导 ./、折叠重复分隔符),
--   用于同会话去重; 大小写保留 —— Windows 上 A.md 与 a.md 视为两条, 这是已知限制。
--   first_declared_at 与 updated_at 分开: 前者首次声明后不变, 后者重声明即刷新,
--   排序与时间窗口都用 updated_at (对外字段 declaredAt / createdAt)。
-- =============================================================================
CREATE TABLE IF NOT EXISTS workspace_artifacts (
    id                VARCHAR(64)  PRIMARY KEY,
    workspace_id      VARCHAR(64)  NOT NULL,
    session_id        VARCHAR(64)  NOT NULL,
    path              VARCHAR(512) NOT NULL,
    path_key          VARCHAR(512) NOT NULL,
    name              VARCHAR(255) NOT NULL,
    bytes             BIGINT       NOT NULL DEFAULT 0,
    source            VARCHAR(32)  NOT NULL DEFAULT 'present_files',
    explanation       VARCHAR(512),
    reverted          BOOLEAN      NOT NULL DEFAULT false,
    first_declared_at TIMESTAMP    NOT NULL,
    updated_at        TIMESTAMP    NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_workspace_artifact_path
    ON workspace_artifacts (session_id, path_key);
CREATE INDEX IF NOT EXISTS idx_workspace_artifact_ws_time
    ON workspace_artifacts (workspace_id, updated_at);
CREATE INDEX IF NOT EXISTS idx_workspace_artifact_session_time
    ON workspace_artifacts (session_id, updated_at);

COMMENT ON TABLE  workspace_artifacts                   IS 'Agent 显式声明的交付物; 文件内容仍在工作区原位';
COMMENT ON COLUMN workspace_artifacts.workspace_id      IS '冗余的空间归属, 供跨会话聚合少一次 join';
COMMENT ON COLUMN workspace_artifacts.path              IS '模型声明的相对路径(清洗后), 重复声明不改写';
COMMENT ON COLUMN workspace_artifacts.path_key          IS '归一化相对路径, 唯一键的一部分; 大小写保留';
COMMENT ON COLUMN workspace_artifacts.source            IS '来源; 本期恒为 present_files';
COMMENT ON COLUMN workspace_artifacts.reverted          IS '声明是否被用户撤回, 与磁盘文件是否存在无关';
COMMENT ON COLUMN workspace_artifacts.first_declared_at IS '首次声明时间, 写入后不变';
COMMENT ON COLUMN workspace_artifacts.updated_at        IS '最近一次声明时间; 排序与窗口过滤用';


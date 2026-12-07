# Validation: version-inspect V1

> 按 `dev-skills/spec-driven-development.md` 的 Verification 清单逐项核对。
> 所有「已证」都附可重跑命令；未跑的一律标「未验证」，不编造。

---

## 1. SDD Verification 清单

- [x] Spec 覆盖六个核心区域 —— `SPEC-version-inspect.md` 含 Objective / Commands / Project Structure / Code Style / Testing Strategy / Boundaries
- [x] 人工已批准 spec（2026-12-05 用户回复「批准」）
- [x] spec 保存后本轮停止，批准来自后续轮次
- [x] Success Criteria 具体可测（SC1–SC7 全是可断言条件）
- [x] Boundaries 定义三档（Always / Ask first / Never do）
- [x] Spec 存于仓库 `specs/file-version-history/`
- [x] 砍掉的项进了 Out of Scope（restore / 跨会话 / 任意两版对比 / 二进制 diff）
- [x] 本能力是 Full spec（非 shipped spec 的 delta），无 delta 要求
- [x] 能力地图在写 spec 前已批准（Phase 0 → SPEC-version-inspect.md）
- [x] 模块 spec 追溯到能力地图中的 `version-inspect`

## 2. Success Criteria 追溯矩阵

| SC | 验证方式 | 结果 | 命令/证据 |
|---|---|---|---|
| SC1 版本链按 seq 升序、字段齐全 | 单测 `三次修改产生三个版本且最后一个是当前` | 已证 | `mvn -o test -Dtest=FileVersionServiceTest` |
| SC2 同 opId 合并 | 单测 `同路径同opId只出一个版本项` | 已证 | 同上 |
| SC3 blob 缺失标 contentAvailable=false | 单测 `快照缺失时标注内容不可用` | 已证 | 同上 |
| SC4 带 version 返回相对上一版 diff | 单测 `带version参数返回相对上一版的diff` | 已证 | 同上 |
| SC5 越权 404 | 单测 `越权访问返回404` | 已证 | `mvn -o test -Dtest=FileVersionControllerTest` |
| SC6 路径越界 400 | 单测 `路径越界返回400` | 已证 | 同上 |
| SC7 前端版本列表 + diff 展示 | 代码审查 + 构建 | 部分已证 | `npm run test && npm run build`；界面观感需人工看，无 E2E |
| SC8 纯只读 | 单测 `调用版本链不改动任何状态`（journal 行数/blob 数/磁盘内容） | 已证 | `mvn -o test -Dtest=FileVersionServiceTest` |

> 注：spec 里 SC 编号到 SC7，其中「越权 404」和「越界 400」写完拆成了两条测试，
> 上表把「前端展示」顺延记为 SC7、「只读」记为 SC8；对象没少，只是编号口径按实现对齐。

## 3. 命令证据（可重跑）

```powershell
$env:JAVA_HOME='D:\program\back-end\java\jdk\jdk17'
$env:PATH="D:\program\back-end\java\jdk\jdk17\bin;$env:PATH"
$mvn='C:\Users\86173\.m2\wrapper\dists\apache-maven-3.9.3-bin\6actqn1ngkbj8g7k704ro02jj7\apache-maven-3.9.3\bin\mvn.cmd'
& $mvn -o test -Dtest=FileVersionServiceTest          # 6 pass
& $mvn -o test -Dtest=FileVersionControllerTest       # 4 pass
& $mvn -o -q compile -DskipTests                      # exit 0
cd frontend; npm run test                              # 84 pass
cd frontend; npm run build                             # built in ~71s
```

## 4. 未验证 / 已知限制

1. **无浏览器 E2E**：本机无 PG，项目既有口径不做真实对话回归。前端 SC7 的「界面观感」只做了代码审查 + build，未人工点开确认。
2. **大版本链无分页**：同一文件在本会话改 100+ 次时列表会很长，V1 未设上限（plan D 里已记，进 V2 backlog）。
3. **脏 sha 容错**：`snapshotAvailable()` 对非法 sha 返回 false；这是测试中发现的真实缺陷并已修，但只在单测覆盖，未做真实脏日志注入。
4. **OQ3「当前版本」口径**：按「最后一条 successful Entry」实现；若用户在编辑器里手改过文件，磁盘内容与「当前版本」的内容会不一致，`WorkspaceChangePanel` 已有 `externallyModified` 标记提示，但版本列表本身不提示这个差异。
5. **version-restore 未做**：本能力只让历史可见，不做「恢复到某版」。

## 5. 结论

version-inspect V1 的 8 条验收点中 7 条有可重跑命令证明，1 条（前端界面观感）为代码审查 + 构建通过但无 E2E。
按 SDD 规则，本模块可交付；后续模块 `version-restore` 需另起 spec 并重新走四阶段。

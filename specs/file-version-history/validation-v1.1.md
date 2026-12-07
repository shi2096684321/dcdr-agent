# Validation: version-inspect V1.1

> 对应 `SPEC-version-inspect-v1.1.md`。按 SDD Verification 清单核对。

## 1. Verification 清单

- [x] Delta spec 覆盖受影响区域（Objective / Commands / Structure / Code Style / Testing / Boundaries / SC / Out of Scope / Open Questions）
- [x] 人工批准 spec（2026-12-05「批准」）
- [x] spec 保存后本轮停止，批准来自后续轮次
- [x] SC1.1–1.7 具体可测
- [x] Boundaries 三档定义
- [x] 本 delta 以 V1 为基线，未重写已发布行为
- [x] 砍掉的项进 Out of Scope（单文件恢复 / 只撤中间轮 / 跨会话 / 批量）

## 2. SC 追溯

| SC | 验证 | 结果 | 证据 |
|---|---|---|---|
| SC1.1 版本项 +3 字段 | `VersionItem` 定义 + `FileVersionServiceTest` | 已证 | 编译通过 + 测试 |
| SC1.2 关联口径与 rewind 一致 | `belongsToTurn` 共享，`SessionRewindServiceTest` 13 项全绿 | 已证 | `mvn -o test -Dtest=...,SessionRewindServiceTest` |
| SC1.3 找不到轮次不关联 | `找不到轮次时不关联` 测试 | 已证 | 同上 |
| SC1.4 前端显示轮次摘要 | `turnLabel` 单测 + 组件模板 | 已证 | `npm run test`（85 项） |
| SC1.5 撤回调现有 rewind('ALL') | 代码审查 + `rewindTurn` | 已证（代码层） | 无 E2E |
| SC1.6 撤回后刷新 | `emit('changed')` → 父组件 `load()`；`load()` 内部刷新版本链 | 已证（代码层） | 无 E2E |
| SC1.7 V1 只读不变 | `调用版本链不改动任何状态` 测试 | 已证 | `FileVersionServiceTest` |

## 3. 命令证据

```
mvn -o test -Dtest=FileVersionServiceTest,FileVersionControllerTest,SessionRewindServiceTest
  → Tests run: 25, Failures: 0, Errors: 0
mvn -o -q compile -DskipTests → exit 0
cd frontend && npm run test → 85 pass
cd frontend && npm run build → ✓ built
read_lints → 0 diagnostics
```

## 4. 未验证 / 限制

1. 无浏览器 E2E：撤回按钮的实际点击流程、确认框、刷新观感未做真实浏览器验证。
2. 一个轮次改多文件时，每个文件的版本项都会显示「撤回这一轮」，点任意一个都撤整轮——这是用户选定的「现有 rewind 够用」语义。
3. 时间边界 ±1s 沿用既有口径；跨秒极近的连续用户消息理论上可能归错轮，属既有边界。

## 5. 结论

V1.1 的 7 条 SC 全部有代码/测试证据；前端交互为代码层已证、无 E2E。模块可交付。

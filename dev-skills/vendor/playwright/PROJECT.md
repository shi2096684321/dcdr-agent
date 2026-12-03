# 本项目适配层（浏览器自动化）

上游 `SKILL.md` 的 `CODEX_HOME` / `$PWCLI` 那段**在本机不成立**，按下面执行。

## 一、本机现状（2026-11-27 实测）

| 项 | 值 |
|---|---|
| `playwright-cli` | **已全局安装**，v0.1.25，在 PATH 上（`npm i -g @playwright/cli@latest`） |
| 浏览器 | 用 `--browser=chrome` 走系统 Chrome，**不需要** `install-browser`（不用下 150MB） |
| 包装脚本 | `dev-skills/vendor/playwright/scripts/playwright_cli.sh`（需要 npx，本机有） |

**首选直接调 `playwright-cli`**，不要绕包装脚本：

```bash
playwright-cli open http://localhost:5173 --browser=chrome
playwright-cli snapshot --filename=home.yaml
```

只有在新机器上没装 CLI 时，才用包装脚本（它靠 `npx --package` 临时拉取）：

```bash
bash dev-skills/vendor/playwright/scripts/playwright_cli.sh open http://localhost:5173
```

## 二、最容易踩的坑：snapshot 不打印到 stdout

`playwright-cli snapshot` 把结果**写进 `.playwright-cli/` 的文件**，终端只回一行链接。
读不到 ref 就等于没法点击，这是第一次用必然卡住的地方：

```bash
playwright-cli snapshot --filename=snap.yaml
cat .playwright-cli/snap.yaml        # 必须这一步才有 e1/e7 这些 ref
```

或者一次性改行为：项目根放 `playwright-cli.json`，内容 `{ "outputMode": "stdout" }`。

## 三、在本项目里的用法

1. **先起服务**：`cd frontend && npm run dev`（5173，`/api` 已代理到 8080）；后端要真数据时
   另起 `mvn spring-boot:run`（需要 `.env` 里的模型 Key）。
2. **登录态**：本项目走 JWT，别每次手填。先手动登一次，然后
   `playwright-cli state-save .playwright-cli/auth.json`，之后 `state-load` 复用。
   该文件含 token，**已在 `.gitignore` 里，不要提交**。
3. **产物目录**：截图/录像/追踪一律放 `output/playwright/`（已 gitignore），
   不要新建 top-level 目录。
4. **验证流式对话**：`ChatView` 的流式渲染是最容易回归的地方 —— 发一句 → `snapshot` 等到
   出现 `[停止]` 或光标消失 → 再比对。别用固定 sleep。
5. **主题**：本项目深色是默认主题，浅色要切 `html[data-theme="light"]`；截图核对颜色时两种都拍。

## 四、Windows 注意事项

- 包装脚本是 bash，只能在 Git Bash 里跑；路径用正斜杠。
- `playwright-cli` 本体是 Node，cmd / PowerShell 里也能直接调。
- 报告里的相对路径会带反斜杠（`.playwright-cli\page-xxx.yml`），照抄给 `cat` 时换成 `/`。

## 五、和已有技能的关系

CodeBuddy 侧已有一个更完整的 `playwright-cli` 技能（300 行命令参考 + 7 个 references），
**能力是超集**。本目录的价值只有两点：换到没有那个插件的工具时能兜底；离线可查。
不要把两者当两套工具混用 —— 命令是同一套，冲突只在于"该读哪份文档"。

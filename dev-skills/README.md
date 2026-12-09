# 开发辅助技能（IDE skill）：怎么装、怎么改

> **边界**：本目录是给 CodeBuddy / Trae 等开发环境用的辅助技能，**不是产品运行时的技能**。
> 产品运行时技能在数据库里，由 `SkillInitializer` / `SkillService` 管理（见 `docs/03-设计与实现/05-专家与技能体系.md`）。

本目录是技能的**唯一真值源**。`.codebuddy/skills/`、`.trae/skills/` 下的 `SKILL.md` 都是
`tools/sync-skills.mjs` 生成的壳，**不要直接改壳**（下次同步会被覆盖）。

```
dev-skills/<name>.md             自写技能：一个文件就是全部内容
dev-skills/vendor/<name>/        第三方技能：整包（可含 references/ scripts/ assets/）
  ├─ SKILL.md                     上游原文件，一字节不改
  ├─ UPSTREAM.md                  来源 commit / 拉取日期 / 保留与省略了什么 / 升级步骤
  ├─ PROJECT.md                   本项目适配层（上游口径与本项目的差异）
  └─ SUMMARY.md                   3 行摘要，渲染进壳的正文（上游 SKILL.md 不能改，所以单独放）
```

## 一、先想清楚装哪种

| | 只给自己用、不进版本库 | 项目里正式用、团队共享 |
|---|---|---|
| 放哪 | `~/.workbuddy/skills/<name>/` | `dev-skills/vendor/<name>/` |
| 跨项目 | ✅ | 只这个仓库 |
| 团队 clone 得到 | ❌ | ✅ |
| 要写 UPSTREAM / PROJECT | 不用 | **必须** |

「复制就能用」只对左边那一列成立。右边那一列多两步，但换来的是可追溯、可升级、跨工具。

## 二、左边：快速试用（3 条命令）

```bash
git clone --depth 1 https://github.com/vercel-labs/agent-skills.git /tmp/agent-skills
cp -r /tmp/agent-skills/skills/web-design-guidelines ~/.workbuddy/skills/
ls ~/.workbuddy/skills/web-design-guidelines/SKILL.md   # 确认整包都在
```

用完不想要就 `rm -rf ~/.workbuddy/skills/<name>`。这一档不进 git，随便试。

## 三、右边：本仓库正式装（5 步）

```bash
# 1. 拉源码到临时目录（别直接往项目里 clone）
git clone --depth 1 https://github.com/openai/skills.git /tmp/openai-skills

# 2. 整包拷进 vendor/，目录名保持和上游一致
cp -r /tmp/openai-skills/skills/.curated/playwright dev-skills/vendor/playwright

# 3. 删掉无功能文件（展示图、别的工具专属清单），并在 UPSTREAM.md 里写明删了什么
rm -rf dev-skills/vendor/playwright/assets dev-skills/vendor/playwright/agents

# 4. 写 UPSTREAM.md 和 PROJECT.md（照现有两个例子改，各 30 行）

# 5. 生成壳 + 校验
node tools/sync-skills.mjs
node tools/sync-skills.mjs --check
```

`UPSTREAM.md` 至少要有：仓库地址、上游路径、**commit SHA**、拉取日期、保留/省略了哪些文件。
没有 commit 的话，半年后没人知道装的是哪个版本，也没法判断上游是否已经修掉了已知问题。

## 四、拷完必须核对的 4 项（踩过才知道）

| 检查项 | 怎么查 | 不查会怎样 |
|---|---|---|
| **目录名 = frontmatter 的 `name`** | `head -3 SKILL.md` 对比目录名 | 部分工具靠 `name` 索引，不一致时技能根本加载不出来。脚本会直接报错拦住 |
| **整包拷，别只拷 SKILL.md** | `grep -o 'references/[a-z-]*\.md' SKILL.md` 看它引用了什么 | 壳指向的文件不存在，agent 一读就断 |
| **frontmatter 干净** | 文件开头必须是第 1 个字符就是 `---` | BOM 或首行缩进会让解析失败。仓库里 `release-notes` 原来就带 BOM + 两个空格 |
| **上游是别的技术栈** | 看规则里的 API 名（`<Link>`、`useState`、`suppressHydrationWarning`） | 照搬会得到"技术上正确但对你项目错误"的建议。必须写 PROJECT.md 换算 |

还有一个容易被忽略的：仓库里如果有 `<name>.zip`，**别拷 zip**。那是给不认 git 的安装器用的，
解开后的目录结构和 `dev-skills/<name>/` 未必一致。

## 五、改技能

```bash
# 自写技能：直接改 dev-skills/<name>.md
# 第三方技能：不改上游文件，差异写进同目录 PROJECT.md，摘要写 SUMMARY.md
node tools/sync-skills.mjs          # 同步到各工具
node tools/sync-skills.mjs --check  # 提交前确认没漂移（有漂移退出码 1）
```

### 两个必须写好的字段

| 字段 | 写在哪 | 决定什么 |
|---|---|---|
| `description` | frontmatter，单行 | **什么时候触发**。把用户可能说的原话放进去（看 `aireview`：「触发词：aireview、/aireview、代码评审、帮我 review…」）。描述不准，内容再好也不会被读到 |
| `summary` | frontmatter，`\|` 块标量，3 行以内 | **壳里显示什么**。壳就是别人打开 `SKILL.md` 第一眼看到的东西，只写「去读某个文件」等于什么都没说。写清：做什么 / 怎么做 / 产出什么 |

第三方技能的 `SKILL.md` 一字节不改，摘要写到同目录 `SUMMARY.md`（纯正文，不要 `#` 标题行）。
两者都没写时脚本退回用 `description` 充当摘要 —— 能看，但通常不如专门写的三行准。

为什么摘要只留三行：`description` 是常驻上下文的，壳的正文只在技能被触发时才读，
但人（和没按指令走的 agent）要靠它判断这技能能不能解决问题。三行足够，再多就是在壳里重写本体了。

## 六、换开发工具

看 `tools/sync-skills.mjs` 顶部的 `TOOLS` 表，加一行目录映射：

```js
const TOOLS = {
  codebuddy: '.codebuddy/skills',
  trae: '.trae/skills',
  claude: '.claude/skills',   // 加这行
};
```

然后 `node tools/sync-skills.mjs --tools=claude`。不认 `SKILL.md` 的工具（如 Cursor 的
`.cursor/rules`）只能靠 `AGENTS.md` 兜底，所以 `AGENTS.md` 第 5 节那几条硬约束必须保持简短完整。

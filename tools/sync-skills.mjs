#!/usr/bin/env node
/**
 * 技能同步 —— 把 dev-skills/ 下的技能本体，生成为各 AI 工具的 SKILL.md 壳。
 *
 * 为什么要这个脚本：
 *   技能格式（SKILL.md + YAML frontmatter）是跨工具通用的，但**目录名是工具特定的**
 *   （.codebuddy/skills、.trae/skills、.claude/skills…）。换工具时如果靠手抄，
 *   规范就会出现 N 份副本，改一处漏一处。
 *   所以拆成「本体 / 壳」：本体只有一份在 dev-skills/，壳由本脚本生成。
 *
 * 改规范 → 只改 dev-skills/<slug>.md → 跑本脚本（或 --check 确认没漂）。
 *
 * 用法：
 *   node tools/sync-skills.mjs                       # 生成到默认工具（codebuddy, trae）
 *   node tools/sync-skills.mjs --tools=claude,trae   # 指定工具
 *   node tools/sync-skills.mjs --check               # 只检查，不写；有漂移则退出码 1
 *
 * 注意：
 *   - 壳文件里会写「勿手改」注释。直接改壳会在下次同步时被覆盖。
 *   - 只增改、不删除。工具目录里有源里不存在的技能（孤儿壳）只报告，不动手删除 ——
 *     删目录是不可逆操作，交给用户判断。
 */

import { readdirSync, readFileSync, writeFileSync, mkdirSync, existsSync, statSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const SRC_DIR = join(ROOT, 'dev-skills');

/** 工具名 → 技能目录（相对仓库根）。换工具在这里加一行即可。 */
const TOOLS = {
  codebuddy: '.codebuddy/skills',
  trae: '.trae/skills',
  claude: '.claude/skills',
};

const DEFAULT_TOOLS = ['codebuddy', 'trae'];

// ---------------------------------------------------------------- frontmatter

/**
 * 极简 frontmatter 解析。认 `key: "value"`、`key: value`，以及 `key: |` 块标量。
 * 不引 js-yaml —— 这几行解析换一个依赖不值当，写错格式时下面的报错足够定位。
 *
 * 块标量是给 `summary` 用的：摘要要分几行写，单行 YAML 里塞换行会读成一整串。
 */
function parseFrontmatter(text, file) {
  const normalized = text.replace(/^\uFEFF/, '');
  const m = normalized.match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n?/);
  if (!m) throw new Error(`${file}：开头不是合法的 frontmatter（应以 --- 起始并以 --- 结束）`);

  const meta = {};
  const lines = m[1].split(/\r?\n/);
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (!line.trim() || line.trim().startsWith('#')) continue;
    // 缩进行属于上一个（块标量或嵌套对象），已在外层消费掉；漏到这里直接忽略
    if (/^\s/.test(line)) continue;

    const idx = line.indexOf(':');
    if (idx < 0) continue;
    const key = line.slice(0, idx).trim();
    let value = line.slice(idx + 1).trim();

    if (/^\|[+-]?$/.test(value) || /^>[+-]?$/.test(value)) {
      const buf = [];
      let j = i + 1;
      for (; j < lines.length; j++) {
        const l = lines[j];
        if (!l.trim()) {
          buf.push('');
          continue;
        }
        if (!/^\s/.test(l)) break;
        buf.push(l.replace(/^ {1,4}/, ''));
      }
      while (buf.length && !buf[buf.length - 1]) buf.pop();
      meta[key] = buf.join('\n');
      i = j - 1;
      continue;
    }

    if (
      (value.startsWith('"') && value.endsWith('"')) ||
      (value.startsWith("'") && value.endsWith("'"))
    ) {
      value = value.slice(1, -1);
    }
    meta[key] = value;
  }
  if (!meta.name) throw new Error(`${file}：frontmatter 缺 name`);
  if (!meta.description) throw new Error(`${file}：frontmatter 缺 description（它决定技能何时被触发）`);

  return { meta, body: normalized.slice(m[0].length) };
}

const q = (s) => `"${String(s).replace(/\\/g, '\\\\').replace(/"/g, '\\"')}"`;

// ---------------------------------------------------------------- 生成壳

/**
 * 壳干三件事：让工具能索引到这个技能（name + description）、让人一眼看懂它是干什么的、
 * 把人指到本体。正文控制在 5 行以内 —— 技能的价值在于「按需加载」，堆内容等于常驻上下文。
 *
 * 摘要（summary）不是可选的：只写「去读某个文件」的壳，打开文件的人和没严格按指令走的
 * agent 都看不出这技能干什么，等于把可发现性换成了省下的那几行 token。
 *
 * 第三方技能（vendor/）多一段：指到 PROJECT.md（本项目适配层）。
 * 那层不能省 —— 上游规则是 React 口径，没有换算说明就会照着错的口径挑刺。
 */
function renderShell(slug, meta, src) {
  const { pointer, projectNotes, summary } = src;
  const lines = ['---', `name: ${q(slug)}`];
  if (meta.version) lines.push(`version: ${q(meta.version)}`);
  lines.push(`description: ${q(meta.description)}`, '---', '');
  lines.push(
    '<!-- 自动生成，请勿手改。由 `node tools/sync-skills.mjs` 从 dev-skills/ 重新生成 -->',
    '',
    `# ${slug}`,
    '',
    ...summary.trim().split('\n'),
    '',
    `**完整规范**：\`${pointer}\` —— 先 Read 再执行，不要只凭上面这段摘要猜测流程。`
  );
  if (projectNotes) {
    lines.push(
      '',
      `**本项目适配层**：\`${projectNotes}\` —— 上游口径与本项目的差异、已由工具强制的护栏。` +
        '执行前必须一起读，否则会按上游的 React 口径产出错误结论。'
    );
  }
  lines.push('');
  return lines.join('\n');
}

// ---------------------------------------------------------------- 主流程

function loadSources() {
  if (!existsSync(SRC_DIR)) throw new Error(`找不到技能本体目录：${SRC_DIR}`);

  const sources = [];

  // 自写技能：dev-skills/<name>.md，单文件就是全部内容
  // README.md 是本目录的说明文档，不是技能 —— 跳过，否则会被当成缺 frontmatter 的技能报错
  for (const file of readdirSync(SRC_DIR).filter((f) => f.endsWith('.md') && f.toUpperCase() !== 'README.MD').sort()) {
    const full = join(SRC_DIR, file);
    const slug = file.replace(/\.md$/, '');
    const { meta, body } = parseFrontmatter(readFileSync(full, 'utf8'), `dev-skills/${file}`);
    if (meta.name !== slug) {
      throw new Error(
        `dev-skills/${file}：frontmatter 的 name（${meta.name}）必须与文件名（${slug}）一致，` +
          '否则不同工具里技能名会和目录对不上'
      );
    }
    if (!body.trim()) throw new Error(`dev-skills/${file}：正文为空，只剩 frontmatter`);
    sources.push({
      slug,
      meta,
      // 摘要优先用 frontmatter 的 summary（分几行写清楚是什么），没写就退回 description
      summary: meta.summary || meta.description,
      pointer: `dev-skills/${slug}.md`,
      projectNotes: null,
    });
  }

  // 第三方技能：dev-skills/vendor/<name>/，整包保留（可能含 references/、scripts/、assets/）
  // 上游文件逐字节不动，本项目差异写在同目录 PROJECT.md，由壳明确要求一起读。
  const vendorDir = join(SRC_DIR, 'vendor');
  if (existsSync(vendorDir)) {
    for (const entry of readdirSync(vendorDir).sort()) {
      const dir = join(vendorDir, entry);
      if (!statSync(dir).isDirectory()) continue;
      const skillFile = join(dir, 'SKILL.md');
      if (!existsSync(skillFile)) {
        throw new Error(`dev-skills/vendor/${entry}：缺少 SKILL.md（第三方技能必须是完整目录）`);
      }
      const { meta } = parseFrontmatter(readFileSync(skillFile, 'utf8'), `dev-skills/vendor/${entry}/SKILL.md`);
      if (meta.name !== entry) {
        throw new Error(
          `dev-skills/vendor/${entry}：SKILL.md 的 name（${meta.name}）必须等于目录名，` +
            '否则壳的目录会和上游对不上'
        );
      }
      const notes = join(dir, 'PROJECT.md');
      // 上游 SKILL.md 一字节不改，所以摘要写在 SUMMARY.md（我们自己的文件，纯正文、无 frontmatter）
      const summaryFile = join(dir, 'SUMMARY.md');
      let summary = meta.summary;
      if (existsSync(summaryFile)) {
        summary = readFileSync(summaryFile, 'utf8')
          .split(/\r?\n/)
          .filter((l) => !l.startsWith('#')) // SUMMARY.md 里不要出现 h1，避免壳里出现两个标题
          .join('\n')
          .trim();
      }
      sources.push({
        slug: entry,
        meta,
        summary: summary || meta.description,
        pointer: `dev-skills/vendor/${entry}/SKILL.md`,
        projectNotes: existsSync(notes) ? `dev-skills/vendor/${entry}/PROJECT.md` : null,
      });
    }
  }

  if (sources.length === 0) throw new Error(`dev-skills/ 下没有任何技能`);
  return sources;
}

function main() {
  const argv = process.argv.slice(2);
  const check = argv.includes('--check');
  const toolsArg = argv.find((a) => a.startsWith('--tools='));
  const tools = toolsArg ? toolsArg.slice('--tools='.length).split(',').map((s) => s.trim()).filter(Boolean) : DEFAULT_TOOLS;

  for (const t of tools) {
    if (!TOOLS[t]) {
      throw new Error(`未知工具：${t}。可选：${Object.keys(TOOLS).join(' / ')}（要加新工具，改本脚本顶部的 TOOLS）`);
    }
  }

  const sources = loadSources();
  const stale = [];
  const written = [];
  /** 不影响退出码的提示：工具目录不存在、孤儿壳等 */
  const notices = [];

  for (const tool of tools) {
    const dir = join(ROOT, TOOLS[tool]);
    if (!existsSync(dir)) {
      notices.push(`${tool}（${TOOLS[tool]} 不存在，已跳过；需要时才创建）`);
      continue;
    }

    for (const src of sources) {
      const { slug, meta } = src;
      const target = join(dir, slug, 'SKILL.md');
      const expected = renderShell(slug, meta, src);

      if (!existsSync(target)) {
        if (check) {
          stale.push(`${relative(ROOT, target)}（缺壳）`);
        } else {
          mkdirSync(dirname(target), { recursive: true });
          writeFileSync(target, expected);
          written.push(relative(ROOT, target));
        }
        continue;
      }

      const actual = readFileSync(target, 'utf8').replace(/^\uFEFF/, '');
      if (actual !== expected) {
        if (!check) {
          writeFileSync(target, expected);
          written.push(relative(ROOT, target));
        } else {
          stale.push(`${relative(ROOT, target)}`);
        }
      }
    }

    // 孤儿壳：工具目录里有、本体目录里没有。只报告，不删。
    for (const entry of readdirSync(dir)) {
      const skillFile = join(dir, entry, 'SKILL.md');
      if (!existsSync(skillFile) || !statSync(join(dir, entry)).isDirectory()) continue;
      if (!sources.some((s) => s.slug === entry)) {
        notices.push(`${tool}：${relative(ROOT, skillFile)} 在本体目录里没有对应文件（孤儿壳，未删除）`);
      }
    }
  }

  // ---------------------------------------------------------------- 输出
  if (check) {
    if (stale.length === 0) {
      console.log(`✅ ${sources.length} 个技能的壳与本体一致（${tools.join(', ')}）`);
      for (const n of notices) console.log(`   跳过：${n}`);
      return;
    }
    console.error(`❌ 有 ${stale.length} 个壳与本体不一致（改完本体忘了同步？）：`);
    for (const f of stale) console.error(`   ${f}`);
    console.error('\n修复：node tools/sync-skills.mjs');
    process.exitCode = 1;
    return;
  }

  if (written.length === 0) {
    console.log(`✅ 已是最新，无需写入（${sources.length} 个技能 × ${tools.length} 个工具）`);
  } else {
    console.log(`✅ 已同步 ${written.length} 个壳（${sources.length} 个技能 × ${tools.join(', ')}）：`);
    for (const f of written) console.log(`   ${f}`);
  }

  if (notices.length) {
    console.log('\n提示：');
    for (const m of notices) console.log(`   ${m}`);
  }
}

try {
  main();
} catch (err) {
  console.error(`❌ ${err.message}`);
  process.exitCode = 1;
}

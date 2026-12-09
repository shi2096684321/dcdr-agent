/**
 * 文档链接检查：扫描 docs/ 与根目录入口文档中的 Markdown 相对链接。
 *
 * 用法：node tools/check-doc-links.mjs
 * 退出码：0 = 全部可解析；1 = 存在断链（逐条列出）。
 *
 * 不检查：http(s)、mailto、file:、data:、页内锚点、以 / 开头的站点绝对路径。
 * 目录链接允许以 / 结尾。
 */
import fs from 'node:fs'
import path from 'node:path'

const ROOT = process.cwd()
const TARGETS = [
  'README.md',
  'AGENTS.md',
  'BUGS.md',
  'docs'
]

const LINK_RE = /!?\[[^\]]*\]\(([^)\s]+)(?:\s+"[^"]*")?\)/g
const SKIP_PREFIX = /^(https?:|mailto:|tel:|data:|file:|\/|#)/

function walk(p, out = []) {
  if (!fs.existsSync(p)) return out
  const stat = fs.statSync(p)
  if (stat.isFile()) {
    if (p.endsWith('.md')) out.push(p)
    return out
  }
  for (const e of fs.readdirSync(p, { withFileTypes: true })) {
    if (e.name === 'node_modules' || e.name === '.git') continue
    walk(path.join(p, e.name), out)
  }
  return out
}

const files = TARGETS.flatMap((t) => walk(path.join(ROOT, t)))
const broken = []

for (const file of files) {
  const rel = path.relative(ROOT, file).split(path.sep).join('/')
  // 归档目录冻结：保留当时路径，不参与链接检查
  if (rel.startsWith('docs/archive/')) continue
  const text = fs.readFileSync(file, 'utf8')
  let m
  while ((m = LINK_RE.exec(text))) {
    const raw = m[1]
    if (!raw || SKIP_PREFIX.test(raw)) continue
    if (raw === 'url' || raw === 'link' || raw === '...') continue
    const target = raw.split(/[?#]/)[0]
    if (!target) continue
    const resolved = path.resolve(path.dirname(file), decodeURIComponent(target))
    if (!fs.existsSync(resolved)) {
      broken.push(`${rel}: ${raw}`)
    }
  }
}

if (broken.length) {
  console.error(`断链 ${broken.length} 条：`)
  for (const b of broken) console.error('  ' + b)
  process.exit(1)
}
console.log(`检查 ${files.length} 个 Markdown 文件，未发现断链`)

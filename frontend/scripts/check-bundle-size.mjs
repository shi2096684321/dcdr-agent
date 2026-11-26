#!/usr/bin/env node
/**
 * 包体积预算校验(第 21 项)。
 * <p>
 * 读 `dist/assets` 的实际产物, 按 gzip 体积与 `scripts/bundle-budget.json` 比对。
 * 为什么按文件而不是按 chunk 名硬编码: manualChunks 的函数分组会随依赖变化调整,
 * 用 `/^element-plus-/` 这种前缀匹配才不会因为 hash 或后缀变化而失配。
 * <p>
 * 用法: `npm run build && npm run size`。退出码非 0 表示超预算。
 */
import { readdirSync, readFileSync } from 'node:fs'
import { gzipSync } from 'node:zlib'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const assetsDir = join(root, 'dist', 'assets')
const budget = JSON.parse(readFileSync(join(root, 'scripts', 'bundle-budget.json'), 'utf8'))

let files
try {
  files = readdirSync(assetsDir)
} catch {
  console.error('[size] 找不到 dist/assets，请先跑 npm run build')
  process.exit(2)
}

const gzipKb = (name) => gzipSync(readFileSync(join(assetsDir, name)), { level: 9 }).length / 1024
const sum = (list, filter) => list.filter(filter).reduce((acc, f) => acc + gzipKb(f), 0)

// 入口 = index-<hash>.js / index-<hash>.css（vite 的固定命名）
const rows = []
const check = (label, actual, limit) => {
  rows.push({ label, actual, limit, ok: actual <= limit })
}

check('入口 JS', sum(files, (f) => /^index-.*\.js$/.test(f)), budget.entryJs)
check('入口 CSS', sum(files, (f) => /^index-.*\.css$/.test(f)), budget.entryCss)
for (const [chunk, limit] of Object.entries(budget.chunks || {})) {
  const re = new RegExp(`^${chunk.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}-.*\\.js$`)
  check(`分包 ${chunk}`, sum(files, (f) => re.test(f)), limit)
}
check('全部 JS', sum(files, (f) => f.endsWith('.js')), budget.totalJs)
check('全部 CSS', sum(files, (f) => f.endsWith('.css')), budget.totalCss)

const pad = (s, n) => String(s).padEnd(n)
console.log(`\n包体积预算（gzip，基准 ${budget._measured_at}）`)
for (const r of rows) {
  console.log(
    `${r.ok ? '  ok  ' : ' OVER '} ${pad(r.label, 18)} ${r.actual.toFixed(1).padStart(8)} KB / 上限 ${String(r.limit).padStart(6)} KB`
  )
}

const over = rows.filter((r) => !r.ok)
if (over.length) {
  console.error(`\n[size] ${over.length} 项超预算：${over.map((r) => r.label).join('、')}`)
  console.error('[size] 确认是有意增加后再改 scripts/bundle-budget.json，别直接调大上限。')
  process.exit(1)
}
console.log('\n[size] 全部在预算内\n')

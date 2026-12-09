<template>
  <!-- 横滚只包住表格：表格 `white-space: pre` 会把容器撑宽，
       底栏若跟着一起被撑，右侧「内联 / 并排」会被推出视口 —— 那正是用户要切换的时候 -->
  <div class="ad-wrap">
    <div class="ad-scroll">
      <table class="ad-tbl">
        <template v-if="mode === 'inline'">
          <tr v-for="(l, i) in lines" :key="i" :class="rowClass(l)">
            <template v-if="l.type === 'skip'">
              <td :colspan="3" class="ad-skip">{{ skipText(l) }}</td>
            </template>
            <template v-else-if="l.type === 'hunk'">
              <td :colspan="3" class="ad-hunk">{{ l.text }}</td>
            </template>
            <template v-else>
              <td class="ad-ln">{{ l.type === 'add' ? '' : l.oldNo }}</td>
              <td class="ad-ln">{{ l.type === 'del' ? '' : l.newNo }}</td>
              <td class="ad-code"><span class="ad-sign">{{ signOf(l) }}</span>{{ l.text || ' ' }}</td>
            </template>
          </tr>
        </template>

        <template v-else>
          <tr v-for="(r, i) in sideRows" :key="i">
            <template v-if="r.skip">
              <td :colspan="4" class="ad-skip">{{ skipText(r.skip) }}</td>
            </template>
            <template v-else>
              <td class="ad-ln">{{ r.left ? r.left.oldNo : '' }}</td>
              <td class="ad-code" :class="{ 'c-del': r.del }">
                <span class="ad-sign">{{ r.del ? '−' : ' ' }}</span>{{ (r.left && r.left.text) || ' ' }}
              </td>
              <td class="ad-ln ad-ln-r">{{ r.right ? r.right.newNo : '' }}</td>
              <td class="ad-code" :class="{ 'c-add': r.add }">
                <span class="ad-sign">{{ r.add ? '+' : ' ' }}</span>{{ (r.right && r.right.text) || ' ' }}
              </td>
            </template>
          </tr>
        </template>
      </table>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  /** 后端 TextDiff.DiffLine：{ type, oldNo, newNo, text, skipped } */
  lines: { type: Array, default: () => [] },
  mode: { type: String, default: 'inline' }
})

function rowClass(l) {
  if (l.type === 'add') return 'r-add'
  if (l.type === 'del') return 'r-del'
  return ''
}

function signOf(l) {
  if (l.type === 'add') return '+'
  if (l.type === 'del') return '−'
  return ' '
}

function skipText(l) {
  const from = l.oldNo
  const to = l.oldNo + (l.skipped || 0) - 1
  return `⋯ 第 ${from}–${to} 行未修改（${l.skipped || 0} 行）`
}

/**
 * 并排视图的行数据：删增按行配对，左右不等长时互补空位。
 * <p>与 WorkspaceChangePanel 里同一套算法 —— 两个面板对同一份 diff 必须给出同一个排版，
 * 否则用户会以为"这里少了一行"。
 */
const sideRows = computed(() => {
  const src = props.lines.filter((l) => l.type !== 'hunk')
  const rows = []
  let i = 0
  while (i < src.length) {
    const l = src[i]
    if (l.type === 'skip') {
      rows.push({ skip: l })
      i++
      continue
    }
    if (l.type === 'del') {
      const dels = []
      while (i < src.length && src[i].type === 'del') dels.push(src[i++])
      const adds = []
      while (i < src.length && src[i].type === 'add') adds.push(src[i++])
      const n = Math.max(dels.length, adds.length)
      for (let k = 0; k < n; k++) rows.push({ del: dels[k], add: adds[k], left: dels[k], right: adds[k] })
      continue
    }
    if (l.type === 'add') {
      rows.push({ add: l, left: null, right: l })
      i++
      continue
    }
    rows.push({ left: l, right: l })
    i++
  }
  return rows
})
</script>

<style scoped>
.ad-wrap {
  display: flex;
  flex-direction: column;
  min-height: 100%;
  background: var(--dcdr-code-bg);
  color: var(--dcdr-code-fg);
}

.ad-tbl {
  border-collapse: collapse;
  min-width: 100%;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.75;
}

.ad-tbl td { padding: 0 8px; white-space: pre; vertical-align: top; }

.ad-ln {
  width: 1%;
  color: var(--dcdr-code-dim);
  text-align: right;
  user-select: none;
  white-space: nowrap;
  border-right: 1px solid var(--dcdr-code-border);
  padding: 0 7px;
}

.ad-ln-r { border-left: 1px solid var(--dcdr-code-border); }

.ad-sign { display: inline-block; width: 1.1em; color: var(--dcdr-code-dim); }
.ad-code { padding-left: 3px; }

/* 颜色 + 底色双重区分：只看色相的话，色弱用户分不出增删。
   用 diff 专用令牌而不是 success/danger：这两个色会随主题翻转，浅色主题下压在深色代码底上看不清 */
.ad-tbl tr.r-add .ad-code,
.ad-tbl .ad-code.c-add {
  color: var(--dcdr-diff-add-fg);
  background: var(--dcdr-diff-add-bg);
}

.ad-tbl tr.r-del .ad-code,
.ad-tbl .ad-code.c-del {
  color: var(--dcdr-diff-del-fg);
  background: var(--dcdr-diff-del-bg);
}

.ad-tbl tr.r-add .ad-sign { color: var(--dcdr-diff-add-fg); }
.ad-tbl tr.r-del .ad-sign { color: var(--dcdr-diff-del-fg); }

.ad-skip,
.ad-hunk {
  white-space: normal;
  text-align: center;
  font-size: var(--dcdr-fs-xs);
  background: var(--dcdr-code-bar);
  color: var(--dcdr-code-dim);
  padding: 3px 8px !important;
  border-top: 1px solid var(--dcdr-code-border);
  border-bottom: 1px solid var(--dcdr-code-border);
}

/* 横滚发生在表格这一层，底栏留在外面（见模板顶部注释） */
.ad-scroll { flex: 1; overflow-x: auto; }
</style>

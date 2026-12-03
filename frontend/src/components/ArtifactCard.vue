<template>
  <!-- .self 不能省：卡片里还有撤销/定位/下载三个按钮，keydown 会从按钮冒泡上来。
       不带 .self 的 .prevent 会吃掉按钮的默认激活（Enter/Space 触发 click），
       结果「Tab 到撤销按回车」= 打开了预览 —— 纯键盘用户看到的按钮全是假的。
       修饰符顺序也不能反：写成 .prevent.self 时 preventDefault 会先执行，照样吃掉按钮 -->
  <div
    class="ac-card"
    :class="{
      'is-active': active,
      'is-deleted': item.changeType === 'deleted',
      'is-reverted': reverted
    }"
    role="button"
    tabindex="0"
    :aria-label="`打开 ${item.name}`"
    @click="$emit('select', item)"
    @keydown.enter.self.prevent="$emit('select', item)"
    @keydown.space.self.prevent="$emit('select', item)"
  >
    <span class="ac-ico" :style="{ '--tone': tone }">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5"
           stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path v-for="(d, i) in paths" :key="i" :d="d" />
      </svg>
    </span>

    <span class="ac-body">
      <span class="ac-name" :title="item.path">{{ item.name }}</span>
      <!-- 第二行：新增看体积，改动看增删行数，删除给行数。改动文件体积对他没有意义 -->
      <span class="ac-meta">
        <template v-if="reverted">
          <span class="ac-dim">{{ meta.label }} · 已撤销</span>
        </template>
        <template v-else-if="missing">
          <span class="ac-del">{{ meta.label }} · 文件已不存在</span>
        </template>
        <template v-else-if="item.changeType === 'deleted'">
          <span class="ac-del">{{ meta.label }} · 已删除 −{{ item.removed || 0 }}</span>
        </template>
        <template v-else-if="item.changeType === 'modified'">
          <span class="ac-dim">{{ meta.label }} ·&nbsp;</span>
          <template v-if="item.binary">
            <span class="ac-dim">内容被覆盖</span>
          </template>
          <template v-else>
            <span class="ac-add">+{{ item.added || 0 }}</span>
            <span class="ac-dim">&nbsp;</span>
            <span class="ac-del">−{{ item.removed || 0 }}</span>
          </template>
        </template>
        <template v-else>
          <span class="ac-dim">{{ meta.label }} · {{ sizeText }}</span>
        </template>
      </span>
    </span>

    <span class="ac-acts">
      <button type="button" title="撤销这次改动" aria-label="撤销" @click.stop="$emit('undo', item)">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"
             stroke-linecap="round" stroke-linejoin="round"><path d="M4 10h9a5 5 0 010 10H8" /><path d="M8 6l-4 4 4 4" /></svg>
      </button>
      <button type="button" title="在空间中查看" aria-label="在空间中查看" @click.stop="$emit('locate', item)">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"
             stroke-linecap="round" stroke-linejoin="round"><path d="M3 7a1 1 0 011-1h5l2 2h8a1 1 0 011 1v9a1 1 0 01-1 1H4a1 1 0 01-1-1z" /></svg>
      </button>
      <!-- 已删除的文件点下载必然 404：置灰，比点下去弹「下载失败」诚实 -->
      <button
        type="button"
        :title="item.changeType === 'deleted' ? '文件已删除，无法下载' : '下载'"
        aria-label="下载"
        :disabled="item.changeType === 'deleted'"
        @click.stop="$emit('download', item)"
      >
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"
             stroke-linecap="round" stroke-linejoin="round"><path d="M12 4v11" /><path d="M8 11l4 4 4-4" /><path d="M5 19h14" /></svg>
      </button>
    </span>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { fmtBytes } from '@/utils/format'
import { kindOf, metaOf, KIND_ICONS } from '@/utils/artifact'

const props = defineProps({
  item: { type: Object, required: true },
  active: { type: Boolean, default: false },
  reverted: { type: Boolean, default: false },
  /** 声明还在, 但磁盘上文件已被删 —— 与"已撤销"是两个独立状态 */
  missing: { type: Boolean, default: false }
})

defineEmits(['select', 'undo', 'download', 'locate'])

const kind = computed(() => kindOf(props.item.path))
const meta = computed(() => metaOf(kind.value))
const paths = computed(() => KIND_ICONS[meta.value.icon] || KIND_ICONS.doc)
const tone = computed(() => `var(--dcdr-${meta.value.tone === 'accent2' ? 'accent-2' : meta.value.tone})`)
const sizeText = computed(() => fmtBytes(props.item.bytes) || '—')
</script>

<style scoped>
.ac-card {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  /* 单行布局：62px 的双行卡片在两列网格里像个小方块，
     扫文件名和类型要上下各看一次；压到 50px 正好一行文字 + 内边距 */
  min-height: 50px;
  padding: 8px 10px 8px 12px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface);
  cursor: pointer;
  text-align: left;
  transition: var(--dcdr-transition-props) var(--dcdr-dur) var(--dcdr-ease);
}

.ac-card:hover { border-color: var(--dcdr-border-strong); background: var(--dcdr-surface-2); }
.ac-card:focus-visible { outline: none; border-color: var(--dcdr-accent-line); }
.ac-card.is-active { border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }

/* 选中态的第二重信号：深色主题下底色差异很小，只靠底色会看不出来 */
.ac-card.is-active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 12px;
  bottom: 12px;
  width: 2px;
  border-radius: 2px;
  background: var(--dcdr-accent);
}

.ac-card.is-deleted .ac-name,
.ac-card.is-reverted .ac-name { text-decoration: line-through; }
.ac-card.is-reverted { opacity: 0.62; }

.ac-ico {
  flex: 0 0 34px;
  width: 34px;
  height: 34px;
  border-radius: 9px;
  display: grid;
  place-items: center;
  color: var(--tone);
  background: color-mix(in srgb, var(--tone) 14%, transparent);
}

.ac-ico svg { width: 17px; height: 17px; }

/* 名称与类型/增删数并排一行：文件名的宽度让给"类型 · 体积"，
   截断的永远是名字（title 里有完整路径），不会把元信息压成省略号 */
.ac-body {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: row;
  align-items: center;
  gap: 8px;
}

.ac-name {
  flex: 0 1 auto;
  min-width: 0;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-1);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.ac-meta {
  flex: 0 0 auto;
  font-size: var(--dcdr-fs-2xs);
  white-space: nowrap;
}
.ac-dim { color: var(--dcdr-text-3); }
.ac-add { color: var(--dcdr-success); }
.ac-del { color: var(--dcdr-danger); }

/* 动作条排在行尾、常驻占位，hover 只切换透明度：
   原先 absolute 盖在右上角，两行布局时遮的是标题空白，改成单行后会正好压住
   "类型 · 体积"——宁可一直留这 72px，也不让按钮和文字抢同一块地方 */
.ac-acts {
  flex: 0 0 auto;
  display: flex;
  gap: 2px;
  opacity: 0;
  transition: opacity var(--dcdr-dur) var(--dcdr-ease);
}

.ac-card:hover .ac-acts,
.ac-card:focus-within .ac-acts { opacity: 1; }

.ac-acts button {
  width: 22px;
  height: 22px;
  padding: 0;
  display: grid;
  place-items: center;
  border: 1px solid var(--dcdr-border);
  border-radius: 6px;
  background: var(--dcdr-surface);
  color: var(--dcdr-text-2);
  cursor: pointer;
}

.ac-acts button:hover { color: var(--dcdr-text-1); border-color: var(--dcdr-border-strong); }
.ac-acts button:disabled { opacity: 0.4; cursor: default; }
.ac-acts button:disabled:hover { color: var(--dcdr-text-2); border-color: var(--dcdr-border); }
.ac-acts svg { width: 13px; height: 13px; }
</style>

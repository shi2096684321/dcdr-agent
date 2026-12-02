<template>
  <div class="hub">
    <!-- 二级导航: 把同类页面收在同一个顶栏入口下。
         顶栏只留"用户此刻想干什么"(对话/创作/专家/自动化…), 具体到哪一页交给这里 -->
    <nav class="hub-nav" role="tablist" aria-label="二级导航">
      <button
        v-for="t in tabs"
        :key="t.key"
        class="hub-tab"
        :class="{ active: tab === t.key }"
        role="tab"
        :aria-selected="tab === t.key"
        :tabindex="tab === t.key ? 0 : -1"
        :title="t.hint"
        @click="select(t.key)"
        @keydown.left.prevent="focusSibling(-1)"
        @keydown.right.prevent="focusSibling(1)"
      >{{ t.label }}</button>
    </nav>

    <div class="hub-body">
      <!-- 直接挂载原有视图, 不为容器改它们的布局:
           它们的根元素都是 flex:1(本就适配 app-main 这个 flex 行容器), 换个父级依然成立;
           一旦在这里另加一层尺寸约束, 各页面自己的滚动行为就会分别出问题 -->
      <slot />
    </div>
  </div>
</template>

<script setup>
/**
 * 二级页容器的外壳 —— 只负责"一排页签 + 一个填满剩余高度的内容区"。
 * <p>
 * 抽出来是因为它已经有三个使用者(专家 / 自动化 / 运维)。三份拷贝必然漂移:
 * 早晚会有一个容器忘了 min-height:0, 表现为"某一页滚动失效"这种只有肉眼能发现的问题。
 */
import { confirmLeave } from '@/utils/unsavedGuard'

const props = defineProps({
  /** [{ key, label, hint }]; hint 作为 title 提示, 说明这一页是干什么的 */
  tabs: { type: Array, required: true },
  /** 当前二级页 key */
  tab: { type: String, required: true }
})
const emit = defineEmits(['update:tab'])

/**
 * 切页签会卸载当前二级页(v-else-if), 画布这类未保存的改动会直接丢: 先过一遍离开守卫。
 * 只有在守卫里登记了「有未保存改动」的页面才会弹确认, 其余页面这里等于直接放行。
 */
async function select(key) {
  if (key === props.tab) return
  if (!(await confirmLeave())) return
  emit('update:tab', key)
}

/** 页签的左右箭头导航：焦点只落在当前页签上，方向键切换时同样过离开守卫 */
function focusSibling(step) {
  const nodes = Array.from(document.querySelectorAll('.hub-nav [role="tab"]'))
  const index = nodes.indexOf(document.activeElement)
  if (index < 0 || !nodes.length) return
  const next = (index + step + nodes.length) % nodes.length
  nodes[next].focus()
  select(props.tabs[next].key)
}
</script>

<style scoped>
.hub { flex: 1; display: flex; flex-direction: column; overflow: hidden; min-width: 0; }

.hub-nav {
  flex: none;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 24px;
  background: var(--dcdr-header-bg);
  border-bottom: 1px solid var(--dcdr-border);
  -webkit-backdrop-filter: blur(14px); backdrop-filter: blur(14px);
}
/* 字号与选中态都对齐 styles/element.css 的 .el-tabs__item:
   运维区顶上是这排二级页签、页内还有一层 el-tabs, 两处字形不同肉眼很明显。
   选中态只靠底色/文字色区分, 不再单独加粗, 否则切换时字宽会跳。 */
.hub-tab {
  padding: 6px 13px;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-3);
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--dcdr-radius-pill);
  cursor: pointer;
  user-select: none;
  transition: background 0.2s, color 0.2s, border-color 0.2s;
}
.hub-tab:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
.hub-tab.active {
  background: var(--dcdr-accent-wash);
  border-color: rgba(46, 167, 255, 0.45);
  color: var(--dcdr-accent-soft);
}

/* 子页要在这里"填满并自己滚": overflow:hidden + min-height:0 缺一个, 长列表就会把外层撑开 */
.hub-body { flex: 1; display: flex; overflow: hidden; min-height: 0; min-width: 0; }

/* 窄屏 / 减少透明度时 base.css 会全局关掉 backdrop-filter(见第 2 项), 而 --dcdr-header-bg
   深色下只有 3% 白 —— 补实色底, 否则下面的内容会贴着页签文字后面滚过去 */
@media (max-width: 768px) {
  .hub-nav { background: var(--dcdr-surface); }
}
</style>

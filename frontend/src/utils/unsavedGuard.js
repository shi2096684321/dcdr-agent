import { ElMessageBox } from 'element-plus'

/**
 * 未保存改动的离开守卫。
 * <p>
 * 本项目没有 vue-router: 一级入口是 App.vue 的 mode, 二级页面是各工作台的页签,
 * 切换靠 v-if / v-else-if 直接卸载组件。所以 onBeforeRouteLeave 用不上,
 * 改动会在组件卸载的那一刻静默丢失。这里提供两道防线:
 * <ol>
 *   <li>关标签页 / 刷新 / 关浏览器: 注册即生效(beforeunload)。</li>
 *   <li>页内切换: 所有「会卸载组件」的入口在动手前先调 confirmLeave() ——
 *       目前接了三处: 左侧图标轨道(App.vue)、工作台页签(HubShell)、快捷键切换(App.vue)。</li>
 * </ol>
 * 用法:
 * <pre>
 *   import { registerUnsavedGuard } from '@/utils/unsavedGuard'
 *   onBeforeUnmount(registerUnsavedGuard(() => dirty.value, '画布改动'))
 * </pre>
 * 新增会丢改动的入口(比如以后加了路由)时, 记得先 await confirmLeave()。
 */

/** @type {Set<{ isDirty: () => boolean, name: string }>} */
const guards = new Set()

function onBeforeUnload(e) {
  if (![...guards].some((g) => g.isDirty())) return
  e.preventDefault()
  // Chrome 需要 returnValue 被赋值才弹原生提示; 文案由浏览器决定, 不允许自定义
  e.returnValue = ''
}

if (typeof window !== 'undefined') window.addEventListener('beforeunload', onBeforeUnload)

/**
 * 登记一个"是否有未保存改动"的判定。返回注销函数(直接交给 onBeforeUnmount 即可)。
 * @param {() => boolean} isDirty 为 true 表示有未保存改动
 * @param {string} [name] 改动的名字, 用在确认文案里, 如「画布改动」
 */
export function registerUnsavedGuard(isDirty, name = '改动') {
  const guard = { isDirty, name }
  guards.add(guard)
  return () => guards.delete(guard)
}

let pending = null

/**
 * 离开前调用。没有任何未保存改动时立即放行; 否则弹确认, 用户选「留下」则不放行。
 * 连点只弹一次(共用同一个确认框)。
 * @param {{ verb?: string }} [opts] verb 用在文案和按钮上, 默认「离开」;
 *   切换工作流 / 新建这类会丢改动的动作传自己的动词, 读起来才像人话
 * @returns {Promise<boolean>} true 表示可以继续
 */
export function confirmLeave({ verb = '离开' } = {}) {
  const guard = [...guards].find((g) => g.isDirty())
  if (!guard) return Promise.resolve(true)
  if (!pending) {
    pending = ElMessageBox.confirm(
      `有未保存的${guard.name}，${verb}后会丢失，确定${verb}？`,
      '未保存的改动',
      { type: 'warning', confirmButtonText: verb, cancelButtonText: '留下', confirmButtonClass: 'el-button--danger' }
    )
      .then(() => true, () => false)
      .finally(() => { pending = null })
  }
  return pending
}

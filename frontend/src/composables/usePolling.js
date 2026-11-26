import { onActivated, onDeactivated, onMounted, onUnmounted } from 'vue'

/**
 * 页面可见时才运行的轮询。
 * <p>
 * 目前唯一生效的是「标签页隐藏时停、重新可见时恢复并立即补跑一次」(visibilitychange)。
 * <p>
 * onActivated / onDeactivated 是为「视图被 KeepAlive 缓存」预留的: 缓存的组件切走时只是
 * deactivated、不会 unmounted, 只在 onUnmounted 里清理的 setInterval 会在后台一直跑。
 * 但当前全项目只有 App.vue 一处 KeepAlive 且只包 ChatView(见 docs/frontend-optimization.md
 * 第 16 项的更正记录), 使用本 composable 的 4 个视图都不在里面 —— 所以这条分支现在不会触发,
 * 只有将来把它们纳入 KeepAlive 才生效, 不要以为"切走就停了"。
 *
 * @param {() => any} fn 每次轮询执行的函数
 * @param {number} interval 间隔(ms)
 * @param {{ immediate?: boolean, autoStart?: boolean }} [opts]
 *   immediate: 启动/恢复时是否先立即执行一次(默认 true)
 *   autoStart: 挂载时是否自动启动(默认 true); 为 false 时需手动 start()
 */
export function usePolling(fn, interval, { immediate = true, autoStart = true } = {}) {
  let timer = null
  let wanted = autoStart // 调用方希望它在跑(与"当前是否可见"分开记)
  let active = true // KeepAlive 激活状态

  const run = () => {
    try {
      const r = fn()
      if (r && typeof r.catch === 'function') r.catch(() => {})
    } catch (e) {
      console.error('[usePolling]', e)
    }
  }
  const tick = () => {
    if (timer || !wanted || !active || document.hidden) return
    if (immediate) run()
    timer = setInterval(run, interval)
  }
  const halt = () => {
    if (timer) { clearInterval(timer); timer = null }
  }
  const onVisibility = () => (document.hidden ? halt() : tick())

  /** 手动启动(或在 autoStart=false 时开始) */
  const start = () => { wanted = true; tick() }
  /** 手动停止, 之后激活/可见也不会自动恢复, 直到再次 start() */
  const stop = () => { wanted = false; halt() }

  onMounted(() => {
    document.addEventListener('visibilitychange', onVisibility)
    tick()
  })
  onActivated(() => { active = true; tick() })
  onDeactivated(() => { active = false; halt() })
  onUnmounted(() => {
    document.removeEventListener('visibilitychange', onVisibility)
    wanted = false
    halt()
  })

  return { start, stop }
}

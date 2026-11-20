/**
 * 平台相关的展示工具：快捷键修饰键在两个平台叫法不同。
 *
 * 为什么要单独抽：全局快捷键的判定是 `e.metaKey || e.ctrlKey`（见 App.vue 的 onKeydown），
 * 两个平台都能按；但此前提示文案全部写死 `⌘`（U+2318），Windows 用户看到的是"按 ⌘1"——
 * 而那个字符在不少 Windows 字体里没有字形，显示成方框或干脆不显示。
 *
 * 判据用 userAgent 而不是 navigator.platform：后者已被废弃，新版浏览器里可能返回空串，
 * 那时会把 Mac 判成非 Mac，用户看到 "Ctrl+K" 却按 ⌘K 也能用，属于"提示与事实不一致"。
 */

export const isMac = /Mac|iPhone|iPad|iPod/.test(navigator.userAgent)

/** 修饰键在提示里的写法：Mac 显示 ⌘，其余显示 Ctrl */
export const MOD_KEY = isMac ? '⌘' : 'Ctrl'

/**
 * 组合键提示文本。
 *
 * Mac 上 Apple 的惯例是紧贴（⌘K），Windows 上习惯带加号（Ctrl+K）。两个都按本平台惯例给，
 * 不要统一成一种：统一成 ⌘ 就是现在这个 bug，统一成 Ctrl 则 Mac 用户永远读不到自己的键名。
 */
export function modHint(key) {
  return isMac ? `⌘${key}` : `Ctrl+${key}`
}

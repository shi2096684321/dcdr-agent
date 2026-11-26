import js from '@eslint/js'
import pluginVue from 'eslint-plugin-vue'
import globals from 'globals'

/**
 * ESLint 扁平配置(第 21 项)。
 * <p>
 * 只启用两类规则, 刻意不做风格检查(缩进 / 引号 / 分号交给编辑器和人):
 * 1. `js.configs.recommended` —— 抓真正的错(重复声明、不可达代码、空的 catch 以外的空块等);
 * 2. `flat/essential` —— Vue 模板/脚本的硬错误(合法模板、v-for 必须带 key 等)。
 * <p>
 * 不启用 `flat/strongly-recommended`、`flat/recommended`: 它们含大量风格与命名偏好,
 * 一次性引入会给这个从没 lint 过的仓库带来上千条历史告警, 反而让新问题淹在里面。
 * 要收紧时按目录逐步加, 别全量开。
 */
export default [
  {
    // dist 是产物; public 里的第三方脚本不归我们管
    ignores: ['dist/**', 'node_modules/**', 'public/**']
  },
  js.configs.recommended,
  ...pluginVue.configs['flat/essential'],
  {
    files: ['**/*.{js,mjs,vue}'],
    languageOptions: {
      ecmaVersion: 'latest',
      sourceType: 'module',
      // 前端代码与 vite/eslint 配置脚本都在这里, 两套全局变量都给, 免得为配置文件单开一段
      globals: { ...globals.browser, ...globals.node }
    },
    rules: {
      // 未使用变量降为 warn: 现有代码里有不少"留着备用"的解构, 先暴露不阻塞
      'no-unused-vars': ['warn', { args: 'none', caughtErrors: 'none', ignoreRestSiblings: true }],
      // 项目有意保留 console.error / console.warn 做本地诊断(错误上报通道是后接的)
      'no-console': 'off',
      // App.vue / IconRail.vue 这类单词组件名是既定结构, 不为它改名
      'vue/multi-word-component-names': 'off'
    }
  },
  {
    // 单元测试文件用 node:test, 里头的 describe/it 是全局
    files: ['**/*.test.js'],
    languageOptions: { globals: { ...globals.node } }
  }
]

import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'
import { visualizer } from 'rollup-plugin-visualizer'
import { fileURLToPath, URL } from 'node:url'
import { readFileSync } from 'node:fs'

/**
 * 顶栏展示的版本号从 package.json 注入(唯一真值源)。
 * <p>
 * 原先 {@code AppHeader.vue} 里硬编码着 "v3.1" —— 而 package.json 当时已是 3.2.0-ui,
 * 于是界面长期显示着两个大版本之前的号。注入之后升级只需改 package.json。
 */
const pkg = JSON.parse(readFileSync(new URL('./package.json', import.meta.url), 'utf-8'))

/**
 * 版本号的虚拟模块。
 * <p>
 * <b>为什么不用 {@code define} 注入</b>: {@code define} 由 vite:define 插件处理,
 * 它按文件扩展名过滤, <b>不覆盖 .vue 的 {@code <script setup>}</b> —— 实测 dev 下
 * {@code __APP_VERSION__} 会原样留在代码里, 浏览器直接抛
 * {@code ReferenceError: __APP_VERSION__ is not defined}, 组件挂载失败。
 * 更麻烦的是 build 时因为走 esbuild 压缩又恰好能替换, 表现为
 * 「构建成功、开发白屏」, 很难联想到是版本号注入的锅。
 * <p>
 * 虚拟模块在 dev 与 build 走的是同一条 import 解析路径, 行为一致。
 */
const appVersionPlugin = {
  name: 'app-version',
  resolveId(id) {
    if (id === 'virtual:app-version') {
      return '\0virtual:app-version'
    }
  },
  load(id) {
    if (id === '\0virtual:app-version') {
      return `export default ${JSON.stringify(pkg.version)}`
    }
  }
}

/**
 * 第三方依赖分包(见 docs/frontend-optimization.md 第 14 项)。
 * <p>
 * 目的: 业务代码改动时, 这些很少变的库文件名 hash 不变, 浏览器缓存继续命中。
 * <p>
 * <b>必须用函数形式, 不能写成 {@code { 'element-plus': ['element-plus'] }}</b>:
 * 对象形式会把该包入口及其全部依赖打进 chunk —— element-plus 会整包进来,
 * 第 10 项的按需引入就白做了。函数形式只给"实际被用到的模块"分组。
 * <p>
 * 刻意不分组的: highlight.js 的语言包(第 13 项按需加载, 归到这里会被拉回首屏)、
 * mermaid / katex / echarts(只在懒加载路径上用到, 交给 Rollup 自动拆, 不会进首屏)。
 * lodash-es / dayjs 也不归组: mermaid 同样依赖它们, 塞进 element-plus 组会把
 * mermaid 才用到的那部分一起拉进首屏; 交给 Rollup 按实际引用关系自动放。
 */
function vendorChunk(id) {
  if (!id.includes('node_modules')) return
  const p = id.replace(/\\/g, '/')
  if (/\/node_modules\/(@vue|vue|pinia)\//.test(p)) return 'vue-vendor'
  if (/\/node_modules\/(element-plus|@element-plus|@floating-ui|@popperjs|@ctrl|async-validator|lodash-unified|memoize-one|normalize-wheel-es|@vueuse)\//.test(p)) return 'element-plus'
  if (/\/node_modules\/(markdown-it|mdurl|linkify-it|uc\.micro|entities|punycode\.js)\//.test(p)) return 'markdown'
  if (/\/node_modules\/highlight\.js\/lib\/core\.js$/.test(p)) return 'markdown'
  if (/\/node_modules\/axios\//.test(p)) return 'axios'
}

export default defineConfig(({ mode }) => ({
  build: {
    rollupOptions: {
      output: { manualChunks: vendorChunk }
    },
    // element-plus 按需后仍有三四百 KB(未压缩), 默认 500KB 警告线偏紧, 放宽一点避免噪音
    chunkSizeWarningLimit: 800
  },
  plugins: [
    vue(),
    appVersionPlugin,
    // Element Plus 按需引入: 编译期把模板里的 el-* 组件 / v-loading 指令改写成具名 import。
    // importStyle: false —— 样式由 main.js 整包引入, 保证 element.css 的覆盖顺序不变。
    // dirs: [] —— 只解析 EP, 不扫描 src/components 自动注册本地组件(本项目都是显式 import)。
    // dts: false —— 纯 JS 项目, 不生成 components.d.ts。
    Components({
      resolvers: [ElementPlusResolver({ importStyle: false })],
      dirs: [],
      dts: false
    }),
    // 体积分析: 只在 `npm run build:analyze`(即 vite build --mode analyze)时生成
    // dist/stats.html, 平时构建不受影响。用 mode 而不是环境变量, 是因为 Windows 的
    // cmd / PowerShell 设环境变量写法不同, 不想为此再加 cross-env 依赖。
    mode === 'analyze' && visualizer({
      filename: 'dist/stats.html',
      gzipSize: true,
      brotliSize: true,
      template: 'treemap'
    })
  ],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  server: {
    port: 5173,
    allowedHosts: ['.ts.net'],
    proxy: {
      '/api': {
        // 默认打 8080; 需要临时连另一份后端(比如验证新代码的 8099 实例)时用
        // VITE_API_TARGET=http://localhost:8099 npm run dev
        target: process.env.VITE_API_TARGET || 'http://localhost:8080',
        changeOrigin: true
      }
    }
  }
}))

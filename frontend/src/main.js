import { createApp } from 'vue'
import { createPinia } from 'pinia'
// Element Plus 组件改为按需引入: 模板里用到的 el-* 组件与 v-loading 指令由
// unplugin-vue-components (vite.config.js) 在编译期自动 import, 未用到的组件不进包。
// 样式仍整包引入一次: element.css / theme.css 里有 41 条 .el-* 覆盖规则依赖
// "EP 样式先于我们的样式加载" 这个顺序, 按需注入样式会打乱顺序导致覆盖失效。
// (见 docs/frontend-optimization.md 第 10 项)
import 'element-plus/dist/index.css'
// Element Plus 暗色变量：靠 <html class="dark"> 生效，具体色值在 theme.css 里被覆盖成我们的令牌
import 'element-plus/theme-chalk/dark/css-vars.css'
// 图标不再全局注册: 项目里用到的图标(AdminView / AuthView / AppHeader)都已在各自文件里
// 局部 import, 全局注册那几百个图标只会白白进主包。新增图标请同样局部 import。
import App from './App.vue'
import '@/styles/index.css'
import { useThemeStore } from '@/stores/theme'
import { installErrorHandlers } from '@/utils/errorReporter'

const app = createApp(App)

// 全局错误兜底(第 21 项): Vue 渲染错误 / 未处理的 Promise 拒绝 / window 运行时错误
// 统一收敛到 utils/errorReporter, 必须在 mount 之前装。上报通道见该文件顶部说明。
installErrorHandlers(app)

const pinia = createPinia()
app.use(pinia)

// 主题要在挂载前初始化一次：index.html 的内联脚本已设好首屏，
// 这里补上"跟随系统"的监听，并保证 Pinia 内的状态与 DOM 一致
useThemeStore(pinia).init()

app.mount('#app')

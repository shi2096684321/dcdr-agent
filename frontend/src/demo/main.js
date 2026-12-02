import { createApp } from 'vue'
import App from './App.vue'
import './styles.css'

// 直接挂到 body：demo 不需要额外的容器 div，也不会与主站的 #app 冲突。
createApp(App).mount(document.body)

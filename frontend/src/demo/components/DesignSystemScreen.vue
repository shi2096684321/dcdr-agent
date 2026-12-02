<script setup>
import { ref } from 'vue'

const toast = ref('')
let toastTimer = null

const colors = [
  { name: '页面底色', token: '--dcdr-bg' },
  { name: '下沉底色', token: '--dcdr-bg-subtle' },
  { name: '卡片 / 面板', token: '--dcdr-surface' },
  { name: '浮层', token: '--dcdr-surface-2' },
  { name: '分割线', token: '--dcdr-border' },
  { name: '主文字', token: '--dcdr-text-1' },
  { name: '次文字', token: '--dcdr-text-2' },
  { name: '弱文字', token: '--dcdr-text-3' },
  { name: '强调色', token: '--dcdr-accent' },
  { name: '第二强调', token: '--dcdr-accent-2' },
  { name: '成功', token: '--dcdr-success' },
  { name: '警告', token: '--dcdr-warning' },
  { name: '危险', token: '--dcdr-danger' }
]

const typeScale = [
  { token: '--dcdr-fs-2xs', size: '12px', use: '时间戳 / 徽标 / 表头' },
  { token: '--dcdr-fs-xs', size: '13px', use: '次要说明 / 密集表格' },
  { token: '--dcdr-fs-sm', size: '14px', use: '表格正文 / 标签 / 胶囊' },
  { token: '--dcdr-fs-base', size: '14px', use: '基准正文' },
  { token: '--dcdr-fs-md', size: '15px', use: '表单控件 / 卡片标题' },
  { token: '--dcdr-fs-lg', size: '16px', use: '面板小节标题' },
  { token: '--dcdr-fs-xl', size: '18px', use: '抽屉标题 / 正文 h2' },
  { token: '--dcdr-fs-2xl', size: '20px', use: '图标按钮字号' },
  { token: '--dcdr-fs-3xl', size: '22px', use: '紧凑指标数字' },
  { token: '--dcdr-fs-4xl', size: '26px', use: '统计大数 / 页面主标题' }
]

const demoInput = ref('')
const toggleOn = ref(true)

function notify(text) {
  toast.value = text
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => { toast.value = '' }, 1800)
}
</script>

<template>
  <section class="dscreen">
    <header class="head">
      <div class="head__text">
        <h2>设计系统</h2>
        <p>令牌来自 styles/theme.css，demo 与主站共用同一套字号、颜色与圆角。</p>
      </div>
      <span class="u-tag u-tag--accent">深色 / 浅色双主题</span>
    </header>

    <div class="grid">
      <section class="sec sec--wide" aria-labelledby="ds-color">
        <div class="sec__head">
          <h3 id="ds-color">颜色</h3>
          <span class="u-hint">两套主题共用结构，只换取值</span>
        </div>
        <div class="swatches">
          <div v-for="color in colors" :key="color.token" class="swatch">
            <span class="swatch__chip" :style="{ background: `var(${color.token})` }" aria-hidden="true" />
            <span class="swatch__meta">
              <strong>{{ color.name }}</strong>
              <code class="mono">{{ color.token }}</code>
            </span>
          </div>
        </div>
      </section>

      <section class="sec" aria-labelledby="ds-type">
        <div class="sec__head">
          <h3 id="ds-type">字号阶梯</h3>
          <span class="u-hint">全站统一 10 档 · 最小 12px</span>
        </div>
        <ul class="scale">
          <li v-for="item in typeScale" :key="item.token">
            <span class="scale__sample" :style="{ fontSize: `var(${item.token})` }">多模态 AI 助手</span>
            <span class="scale__meta">
              <code class="mono">{{ item.token }}</code>
              <small>{{ item.size }} · {{ item.use }}</small>
            </span>
          </li>
        </ul>
      </section>

      <section class="sec" aria-labelledby="ds-button">
        <div class="sec__head">
          <h3 id="ds-button">按钮</h3>
          <span class="u-hint">悬停抬升 1px，按下回落</span>
        </div>
        <div class="row">
          <button class="u-btn u-btn--primary" type="button" @click="notify('主要按钮（demo）')">开始对话</button>
          <button class="u-btn" type="button" @click="notify('次要按钮（demo）')">查看详情</button>
          <button class="u-btn u-btn--ghost" type="button" @click="notify('幽灵按钮（demo）')">取消</button>
          <button class="u-btn u-btn--danger" type="button" @click="notify('危险操作（demo）')">删除</button>
        </div>
        <div class="row">
          <button class="u-btn u-btn--primary u-btn--sm" type="button">小号</button>
          <button class="u-btn u-btn--primary" type="button">默认</button>
          <button class="u-btn u-btn--primary u-btn--lg" type="button">大号</button>
          <button class="u-btn" type="button" disabled>禁用</button>
          <button class="u-icon-btn" type="button" aria-label="更多">
            <svg viewBox="0 0 24 24" fill="none" aria-hidden="true"><circle cx="6" cy="12" r="1.4" fill="currentColor" /><circle cx="12" cy="12" r="1.4" fill="currentColor" /><circle cx="18" cy="12" r="1.4" fill="currentColor" /></svg>
          </button>
        </div>
      </section>

      <section class="sec" aria-labelledby="ds-form">
        <div class="sec__head">
          <h3 id="ds-form">表单</h3>
          <span class="u-hint">焦点用 3px 强调色外圈</span>
        </div>
        <label class="field">
          <span class="u-label">搜索</span>
          <input v-model="demoInput" class="u-input" type="text" placeholder="输入关键词" />
        </label>
        <div class="row row--between">
          <span class="field__text">深度思考 <small>仅思考型模型生效</small></span>
          <button class="switch" :class="{ 'is-on': toggleOn }" type="button" role="switch" :aria-checked="toggleOn" @click="toggleOn = !toggleOn">
            <span />
          </button>
        </div>
        <div class="seg" role="group" aria-label="视图切换">
          <button class="seg__item is-active" type="button">对话</button>
          <button class="seg__item" type="button">空间</button>
          <button class="seg__item" type="button">创作</button>
        </div>
      </section>

      <section class="sec" aria-labelledby="ds-status">
        <div class="sec__head">
          <h3 id="ds-status">标签与状态</h3>
          <span class="u-hint">状态用小圆点，不用实心色块</span>
        </div>
        <div class="row">
          <span class="u-tag">默认</span>
          <span class="u-tag u-tag--accent">已就绪</span>
          <span class="u-tag u-tag--warn">处理中</span>
          <span class="u-tag u-tag--danger">失败</span>
        </div>
        <div class="row">
          <span class="dotline"><span class="dcdr-dot" />运行中</span>
          <span class="dotline"><span class="dcdr-dot is-warn" />等待审批</span>
          <span class="dotline"><span class="dcdr-dot is-danger" />已中断</span>
          <span class="dotline"><span class="dcdr-dot is-idle" />已归档</span>
        </div>
        <div class="row">
          <button class="dcdr-pill is-active" type="button">全部</button>
          <button class="dcdr-pill" type="button">已就绪</button>
          <button class="dcdr-pill" type="button">处理中</button>
        </div>
      </section>

      <section class="sec" aria-labelledby="ds-card">
        <div class="sec__head">
          <h3 id="ds-card">卡片</h3>
          <span class="u-hint">16px 外圆角 / 10px 内圆角</span>
        </div>
        <div class="sample">
          <div class="sample__head">
            <span class="u-label">本次会话</span>
            <span class="u-tag u-tag--accent">实时</span>
          </div>
          <strong class="sample__value mono">2,418</strong>
          <span class="sample__hint">token · 6.8s · 工具调用 3 次</span>
          <div class="sample__bars" aria-hidden="true">
            <i style="width: 38%" /><i style="width: 72%" /><i style="width: 54%" /><i style="width: 86%" />
          </div>
        </div>
      </section>

      <section class="sec" aria-labelledby="ds-key">
        <div class="sec__head">
          <h3 id="ds-key">键盘与空状态</h3>
          <span class="u-hint">Tab 只到可操作元素</span>
        </div>
        <div class="row">
          <span class="u-kbd">Ctrl</span><span class="u-kbd">K</span>
          <span class="u-kbd">↵</span>
          <span class="u-kbd">Esc</span>
          <span class="u-hint">命令面板 / 发送 / 关闭</span>
        </div>
        <div class="empty">
          <span class="empty__icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none">
              <rect x="4" y="5.4" width="16" height="13.2" rx="2.4" stroke="currentColor" stroke-width="1.6" />
              <path d="M8 10.4h8M8 14h5" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
            </svg>
          </span>
          <strong>还没有产物</strong>
          <p>完成一次对话后，生成的文档与图片会出现在这里。</p>
          <button class="u-btn u-btn--sm" type="button" @click="notify('开始对话（demo）')">开始对话</button>
        </div>
      </section>

      <section class="sec sec--wide" aria-labelledby="ds-motion">
        <div class="sec__head">
          <h3 id="ds-motion">动效与层级</h3>
          <span class="u-hint">180ms · cubic-bezier(0.2, 0.8, 0.2, 1)</span>
        </div>
        <dl class="facts">
          <div><dt>过渡属性</dt><dd class="mono">color / background / border / box-shadow / opacity / transform</dd></div>
          <div><dt>禁止写法</dt><dd>transition: all（会带动 width / padding 触发重排）</dd></div>
          <div><dt>弹层层级</dt><dd class="mono">viewer 200 · modal 3000 · palette 3200 · preview 9999</dd></div>
          <div><dt>减少动态</dt><dd>prefers-reduced-motion 下全部静止</dd></div>
        </dl>
      </section>
    </div>

    <Transition name="toast">
      <p v-if="toast" class="toast" role="status">{{ toast }}</p>
    </Transition>
  </section>
</template>

<style scoped>
.dscreen {
  position: relative;
  flex: 1;
  min-width: 0;
  overflow-y: auto;
  padding: 22px 24px 28px;
}

.head {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  margin-bottom: 18px;
}

.head__text h2 {
  font-size: var(--dcdr-fs-3xl);
  font-weight: 600;
  letter-spacing: -0.01em;
}

.head__text p {
  margin-top: 4px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
}

.head > .u-tag {
  margin-left: auto;
  height: 24px;
  flex: none;
}

.grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  align-items: start;
}

.sec {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface-glass);
}

.sec--wide {
  grid-column: 1 / -1;
}

.sec__head {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.sec__head h3 {
  font-size: var(--dcdr-fs-sm);
  font-weight: 600;
}

.sec__head .u-hint {
  margin-left: auto;
}

/* ---------- 颜色 ---------- */
.swatches {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 8px;
}

.swatch {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 8px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
}

.swatch__chip {
  width: 26px;
  height: 26px;
  flex: none;
  border-radius: 7px;
  border: 1px solid var(--dcdr-border-strong);
}

.swatch__meta {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.swatch__meta strong {
  font-size: var(--dcdr-fs-2xs);
  font-weight: 500;
  color: var(--dcdr-text-2);
}

.swatch__meta code {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

/* ---------- 字号 ---------- */
.scale {
  list-style: none;
  display: flex;
  flex-direction: column;
}

.scale li {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding: 6px 0;
  border-bottom: 1px dashed var(--dcdr-border);
}

.scale li:last-child {
  border-bottom: 0;
}

.scale__sample {
  flex: none;
  min-width: 190px;
  color: var(--dcdr-text-1);
}

.scale__meta {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin-left: auto;
  text-align: right;
}

.scale__meta code {
  color: var(--dcdr-accent-soft);
  font-size: var(--dcdr-fs-2xs);
}

.scale__meta small {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

/* ---------- 通用行 ---------- */
.row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.row--between {
  justify-content: space-between;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field__text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: var(--dcdr-fs-xs);
}

.field__text small {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.switch {
  width: 34px;
  height: 20px;
  padding: 2px;
  border-radius: 999px;
  border: 1px solid var(--dcdr-border-strong);
  background: var(--dcdr-surface-2);
  transition: background-color var(--dcdr-dur) var(--dcdr-ease), border-color var(--dcdr-dur) var(--dcdr-ease);
}

.switch span {
  display: block;
  width: 14px;
  height: 14px;
  border-radius: 50%;
  background: var(--dcdr-text-3);
  transition: transform var(--dcdr-dur) var(--dcdr-ease), background-color var(--dcdr-dur) var(--dcdr-ease);
}

.switch.is-on {
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
}

.switch.is-on span {
  transform: translateX(14px);
  background: var(--dcdr-accent);
}

.seg {
  display: inline-flex;
  align-self: flex-start;
  gap: 2px;
  padding: 3px;
  border: 1px solid var(--dcdr-border);
  border-radius: 10px;
  background: var(--dcdr-surface-faint);
}

.seg__item {
  height: 26px;
  padding: 0 13px;
  border-radius: 7px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
}

.seg__item:hover {
  color: var(--dcdr-text-1);
}

.seg__item.is-active {
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent-soft);
  font-weight: 500;
}

.dotline {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-2xs);
}

/* ---------- 样例卡 ---------- */
.sample {
  padding: 12px 14px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
}

.sample__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.sample__value {
  display: block;
  margin-top: 8px;
  font-size: var(--dcdr-fs-4xl);
  font-weight: 600;
}

.sample__hint {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.sample__bars {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-top: 10px;
}

.sample__bars i {
  height: 4px;
  border-radius: 999px;
  background: var(--dcdr-accent);
  opacity: 0.5;
}

.sample__bars i:last-child {
  opacity: 0.9;
}

/* ---------- 空状态 ---------- */
.empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  padding: 18px;
  border: 1px dashed var(--dcdr-border-strong);
  border-radius: var(--dcdr-radius-inner);
  text-align: center;
}

.empty__icon {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  border-radius: 10px;
  border: 1px solid var(--dcdr-border);
  color: var(--dcdr-text-3);
  background: var(--dcdr-surface-2);
}

.empty__icon svg {
  width: 18px;
  height: 18px;
}

.empty strong {
  font-size: var(--dcdr-fs-sm);
  font-weight: 500;
}

.empty p {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  max-width: 34ch;
}

.empty .u-btn {
  margin-top: 4px;
}

/* ---------- 事实表 ---------- */
.facts {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 24px;
}

.facts div {
  display: flex;
  gap: 12px;
  padding: 8px 0;
  border-bottom: 1px dashed var(--dcdr-border);
  font-size: var(--dcdr-fs-xs);
}

.facts dt {
  flex: none;
  width: 76px;
  color: var(--dcdr-text-3);
}

.facts dd {
  margin: 0;
  color: var(--dcdr-text-2);
}

.toast {
  position: fixed;
  left: 50%;
  bottom: 24px;
  z-index: var(--dcdr-z-palette);
  transform: translateX(-50%);
  padding: 8px 14px;
  border: 1px solid var(--dcdr-border-strong);
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-surface-2);
  color: var(--dcdr-text-1);
  font-size: var(--dcdr-fs-xs);
  box-shadow: var(--dcdr-shadow-pop);
  white-space: nowrap;
}

.toast-enter-active,
.toast-leave-active {
  transition: opacity var(--dcdr-dur) var(--dcdr-ease), transform var(--dcdr-dur) var(--dcdr-ease);
}

.toast-enter-from,
.toast-leave-to {
  opacity: 0;
  transform: translate(-50%, 6px);
}

@media (max-width: 1000px) {
  .grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .facts {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 860px) {
  .dscreen {
    padding: 18px 14px 24px;
  }

  .head {
    flex-direction: column;
    gap: 10px;
  }

  .head > .u-tag {
    margin-left: 0;
  }

  .scale__meta small {
    display: none;
  }

  .swatches {
    grid-template-columns: repeat(auto-fill, minmax(130px, 1fr));
  }
}
</style>

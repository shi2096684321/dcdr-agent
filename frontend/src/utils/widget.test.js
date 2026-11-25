import test from 'node:test'
import assert from 'node:assert/strict'

import { sanitizeWidgetHtml, buildWidgetSrcdoc, widgetsFromInvocations } from './widget.js'
import { isInterjection, stripInterjectMarker } from './interject.js'

// ===== 清洗: 这些都是"必须被拒/被剥掉"的东西 =====

test('脚本块连内容一起删', () => {
  const r = sanitizeWidgetHtml('<div>营收</div><script>alert(document.cookie)</script>')
  assert.equal(r.ok, true)
  assert.ok(!r.html.includes('script'))
  assert.ok(!r.html.includes('alert'), '脚本正文不能当文本留下')
  assert.ok(r.html.includes('营收'))
})

test('on* 事件属性一律剥掉', () => {
  const r = sanitizeWidgetHtml('<div onclick="steal()" onmouseover="x()">安全内容</div>')
  assert.equal(r.ok, true)
  assert.ok(!/onclick|onmouseover/i.test(r.html))
  assert.ok(r.html.includes('安全内容'))
})

test('外链资源不保留(img 不在白名单, a 的 href 只剩锚点)', () => {
  const r = sanitizeWidgetHtml(
    '<div><img src="https://attacker.example/beacon.gif">'
    + '<a href="https://attacker.example">点我</a><a href="#sec">图例</a></div>')
  assert.equal(r.ok, true)
  assert.ok(!r.html.includes('<img'))
  assert.ok(!r.html.includes('attacker.example'))
  assert.ok(r.html.includes('href="#sec"'))
  assert.ok(r.html.includes('点我'))
})

test('style 里的 url() 会发起外链请求 -> 整个属性剥掉', () => {
  const r = sanitizeWidgetHtml(
    '<div style="background:url(https://attacker.example/x.png)">图表</div>'
    + '<div style="color:#333;font-size:12px">说明</div>')
  assert.equal(r.ok, true)
  assert.ok(!r.html.includes('url('))
  assert.ok(!r.html.includes('attacker.example'))
  assert.ok(r.html.includes('color:#333'), '纯样式要保留, 否则图表样式全丢')
})

test('超过字节上限直接拒(不截断)', () => {
  const r = sanitizeWidgetHtml('<div>' + 'x'.repeat(300) + '</div>', { maxBytes: 100 })
  assert.equal(r.ok, false)
  assert.ok(r.reason.includes('超过上限'))
})

test('清洗后什么都不剩 -> 拒, 且给出原因', () => {
  assert.equal(sanitizeWidgetHtml('').ok, false)
  assert.equal(sanitizeWidgetHtml('   ').ok, false)
  const onlyScript = sanitizeWidgetHtml('<script>draw()</script>')
  assert.equal(onlyScript.ok, false)
  assert.ok(onlyScript.reason.includes('清空'))
})

test('SVG 的大小写敏感属性必须原样保留', () => {
  const r = sanitizeWidgetHtml(
    '<svg viewBox="0 0 100 100" width="100" height="100">'
    + '<rect x="10" y="10" width="40" height="40" fill="#4a9eff"/>'
    + '<path d="M0 0 L50 50"/></svg>')
  assert.equal(r.ok, true)
  assert.ok(r.html.includes('viewBox'), 'viewbox 小写后 SVG 直接不画')
  assert.ok(r.html.includes('<rect'))
  assert.ok(r.html.includes('<path'))
})

test('未知标签: 去掉标签保留文本', () => {
  const r = sanitizeWidgetHtml('<marquee>滚动文字</marquee>')
  assert.equal(r.ok, true)
  assert.ok(!r.html.includes('marquee'))
  assert.ok(r.html.includes('滚动文字'))
})

// ===== srcdoc: sandbox 之外的第二个闸 =====

test('srcdoc 带 CSP, 禁掉一切外部资源与脚本', () => {
  const doc = buildWidgetSrcdoc('<div>ok</div>')
  assert.ok(doc.includes('Content-Security-Policy'))
  assert.ok(doc.includes("default-src 'none'"))
  assert.ok(doc.includes("<div>ok</div>"))
})

// ===== 历史回放: 从工具参数重建 =====

test('从 toolInvocations 重建组件(刷新后的路径)', () => {
  const invocations = [
    { name: 'web_search', arguments: '{"query":"x"}' },
    { name: 'show_widget', arguments: JSON.stringify({ html: '<svg viewBox="0 0 4 4"><rect x="0" y="0" width="2" height="2"/></svg>' }) },
    { name: 'show_widget', arguments: '{"html":"<script>bad()</script>"}' }, // 被洗空, 丢弃
    { name: 'show_widget', arguments: '不是 JSON' } // 坏参数跳过, 不能让整条消息炸掉
  ]
  const widgets = widgetsFromInvocations(invocations)
  assert.equal(widgets.length, 1)
  assert.ok(widgets[0].includes('<svg'))
})

// ===== 插话标记 =====

test('插话标记: 能识别, 能剥掉, 不误伤普通消息', () => {
  const marked = '[等待期间补充·任务仍在进行，请并入当前任务继续，不要重新开始]\n顺便把 README 补一句'
  assert.equal(isInterjection(marked), true)
  assert.equal(stripInterjectMarker(marked), '顺便把 README 补一句')

  assert.equal(isInterjection('普通问题'), false)
  assert.equal(stripInterjectMarker('普通问题'), '普通问题')
  assert.equal(isInterjection(null), false)
})

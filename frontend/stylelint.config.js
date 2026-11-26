/**
 * Stylelint 配置(第 21 项)。
 * <p>
 * **刻意不 extends `stylelint-config-standard`**: 那套规则会一次性报出上千条历史风格问题
 * (颜色函数写法、简写冗余、选择器顺序……), 与本次优化的目标无关, 只会把真正要守的
 * 三条挡在后面。这里只启用"改完还会退回去"的护栏规则, 全部对应 docs/frontend-optimization.md
 * 里已经做过的第 1 / 6 项。
 * <p>
 * 什么时候再加规则: 先跑一遍看命中数, 命中数在两位数以内、且都是真问题, 再开。
 */
export default {
  overrides: [
    // .vue 单文件组件要用 postcss-html 才能解析 <style> 块(含 <style scoped src>)
    { files: ['**/*.vue'], customSyntax: 'postcss-html' }
  ],
  rules: {
    'declaration-property-value-disallowed-list': {
      // 第 1 项: transition: all 会把 width / padding 也带进过渡, hover 时触发重排。
      // 统一用 var(--dcdr-transition-props) 声明要过渡的属性。
      '/^transition$/': ['/\\ball\\b/'],
      '/^transition-property$/': ['/\\ball\\b/'],
      // 第 6 项: 3000–3999 是弹层区间, 一律走 --dcdr-z-modal / --dcdr-z-palette。
      // 只拦这一段, 免得把侧栏 z-index: 60、顶栏 z-index: 2 这类局部层级也算成违规。
      '/^z-index$/': ['/^3\\d{3}$/']
    }
  }
}

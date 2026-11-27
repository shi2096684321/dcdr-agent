/**
 * 正文里被 markdown-it linkify 误判成域名的源码文件名, 还原成纯文本。
 *
 * <p>为什么需要这一步: `linkify: true` 的模糊匹配按 TLD 表判断, 而 `.md`(摩尔多瓦)、
 * `.sh`(圣赫勒拿)、`.py`(巴拉圭) 等都是真实顶级域 —— 于是 `README.md`、`run.sh`、`user.py`
 * 这类文件名会被渲染成 `<a href="http://README.md">`, 在正文里凭空多出一段蓝色英文,
 * 点开还是打不开的死链。模型答技术问题时常带文件名, 命中率不低。
 *
 * <p>只还原「锚文本 == 主机名」且只有一段主机名的裸链接:
 * - 显式写的 `[README.md](https://github.com/x/README.md)` 主机名与锚文本不同, 不受影响;
 * - `www.foo.md` / `sub.foo.md` 有两段以上, 视为真实域名, 不受影响。
 */

/** 源码/数据文件后缀 —— 与 TLD 表重合的那些 */
const FILE_EXT = [
  'md', 'markdown', 'txt', 'py', 'sh', 'bash', 'js', 'mjs', 'cjs', 'ts', 'tsx', 'jsx',
  'vue', 'java', 'kt', 'kts', 'sql', 'yml', 'yaml', 'xml', 'html', 'css', 'scss', 'less',
  'json', 'toml', 'ini', 'properties', 'csv', 'go', 'rs', 'rb', 'php', 'c', 'h', 'cpp', 'hpp'
].join('|')

const FILE_NAME = new RegExp(`\\.(?:${FILE_EXT})$`, 'i')

/** 裸域名被 linkify 补成 http(s):// 的锚点 */
const AUTO_LINK = /<a href="https?:\/\/([^"/?#]+)"[^>]*>([\s\S]*?)<\/a>/g

/**
 * @param {string} html markdown-it 渲染结果
 * @returns {string} 同样的 html, 但源码文件名不再是链接
 */
export function unlinkFileNames(html) {
  // 大多数气泡里没有链接, 先做一次极便宜的判断, 避免每次都对长文本跑正则
  if (!html || html.indexOf('<a ') === -1) return html
  return html.replace(AUTO_LINK, (whole, host, text) => {
    if (text !== host) return whole
    if (host.split('.').length !== 2) return whole
    return FILE_NAME.test(host) ? text : whole
  })
}

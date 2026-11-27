import test from 'node:test'
import assert from 'node:assert/strict'
import { unlinkFileNames } from './markdownLink.js'

/**
 * 正文里源码文件名被 linkify 当域名的回归用例。
 * <p>
 * 断言的是"渲染后再还原", 所以输入直接用 markdown-it 真实产出的锚点形状
 * (link_open 规则会给站外链接补 target / rel)。
 */

const link = (host, text = host) =>
  `<p><a href="http://${host}" target="_blank" rel="noopener noreferrer">${text}</a></p>`

test('源码文件名还原成纯文本', () => {
  for (const name of ['README.md', 'AGENTS.md', 'run.sh', 'user.py', 'main.go']) {
    assert.equal(unlinkFileNames(link(name)), `<p>${name}</p>`, name)
  }
})

test('真实域名保持链接', () => {
  for (const host of ['example.com', 'github.io', 'www.foo.md', 'sub.foo.md']) {
    assert.equal(unlinkFileNames(link(host)), link(host), host)
  }
})

test('显式链接的锚文本与主机名不同时不处理', () => {
  const html = link('github.com', 'README.md')
  assert.equal(unlinkFileNames(html), html)
})

test('大小写不敏感, 且能一次处理多个链接', () => {
  const html = link('README.MD') + link('a.com') + link('run.sh')
  assert.equal(unlinkFileNames(html), '<p>README.MD</p>' + link('a.com') + '<p>run.sh</p>')
})

test('没有链接 / 空值时原样返回', () => {
  assert.equal(unlinkFileNames('<p>纯文本</p>'), '<p>纯文本</p>')
  assert.equal(unlinkFileNames(''), '')
  assert.equal(unlinkFileNames(null), null)
})

import test from 'node:test'
import assert from 'node:assert/strict'
import { typeLabel, shortTime, currentIndexOf, versionLabel, turnLabel } from './fileVersions.js'

test('typeLabel: 已知类型给中文, 未知原样', () => {
  assert.equal(typeLabel('CREATE'), '创建')
  assert.equal(typeLabel('EDIT'), '编辑')
  assert.equal(typeLabel('WEIRD'), 'WEIRD')
  assert.equal(typeLabel(null), '改动')
})

test('shortTime: 取 ISO 时间的时间部分', () => {
  assert.equal(shortTime('2026-12-05T14:32:10Z'), '14:32:10')
  assert.equal(shortTime('not-a-time'), 'not-a-time')
  assert.equal(shortTime(''), '')
})

test('currentIndexOf: 返回当前版本序号, 找不到返回 0', () => {
  assert.equal(currentIndexOf([{ isCurrent: false }, { isCurrent: true }]), 2)
  assert.equal(currentIndexOf([{ isCurrent: false }]), 0)
  assert.equal(currentIndexOf(null), 0)
})

test('versionLabel: 当前版本带标注', () => {
  assert.equal(versionLabel({ isCurrent: true }, 2), 'v3 · 当前')
  assert.equal(versionLabel({ isCurrent: false }, 0), 'v1')
})

test('turnLabel: 轮次摘要, 无轮次返回空串', () => {
  assert.equal(turnLabel(3, '加个页脚'), '第 3 轮 · 加个页脚')
  assert.equal(turnLabel(2, ''), '第 2 轮')
  assert.equal(turnLabel(0, 'x'), '')
})

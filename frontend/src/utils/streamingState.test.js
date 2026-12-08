import test from 'node:test'
import assert from 'node:assert/strict'
import { describeStreamingState } from './streamingState.js'

test('无状态、无内容时显示「思考中」', () => {
  assert.equal(describeStreamingState(), '思考中')
  assert.equal(describeStreamingState({ seconds: 0 }), '思考中')
})

test('秒数只在大于 0 时追加，避免刚发送就显示 0s', () => {
  assert.equal(describeStreamingState({ seconds: 5 }), '思考中（5s）')
  assert.equal(describeStreamingState({ seconds: -1 }), '思考中')
})

test('后端 status 文案最具体，优先于其它阶段', () => {
  const label = describeStreamingState({ hint: '正在整理上下文…', hasTrace: true, hasContent: true, seconds: 3 })
  assert.equal(label, '正在整理上下文…（3s）')
})

test('空 status 不遮盖阶段文案', () => {
  assert.equal(describeStreamingState({ hint: '   ', seconds: 2 }), '思考中（2s）')
})

test('有思考时间线但尚无正文时显示「正在深度思考」', () => {
  assert.equal(describeStreamingState({ hasTrace: true, seconds: 8 }), '正在深度思考（8s）')
})

test('正文开始流式输出后仍保留阶段提示', () => {
  assert.equal(describeStreamingState({ hasTrace: true, hasContent: true, seconds: 12 }), '正在生成回答（12s）')
})

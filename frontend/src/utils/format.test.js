import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  fmtBytes,
  fmtCompact,
  fmtDate,
  fmtDateTime,
  fmtDateTimeSec,
  fmtDuration,
  fmtNumber,
  fmtPercent,
  fmtRelative,
  styleLabel
} from './format.js'

test('fmtDate 兼容 ISO / 空格分隔 / Date / 数组 / 时间戳', () => {
  assert.equal(fmtDate('2026-11-27T10:59:30'), '2026-11-27')
  assert.equal(fmtDate('2026-11-27 10:59:30'), '2026-11-27')
  assert.equal(fmtDate(new Date(2026, 10, 27)), '2026-11-27')
  // Jackson 把 LocalDateTime 序列化成数组时要能接住
  assert.equal(fmtDate([2026, 11, 27, 10, 59, 30]), '2026-11-27')
})

test('fmtDateTime / fmtDateTimeSec 默认不带秒', () => {
  assert.equal(fmtDateTime('2026-11-27T09:05:07'), '2026-11-27 09:05')
  assert.equal(fmtDateTimeSec('2026-11-27T09:05:07'), '2026-11-27 09:05:07')
})

test('空值与非法输入统一给 -，不抛异常', () => {
  for (const v of [null, undefined, '', '不是时间', {}, NaN]) {
    assert.equal(fmtDate(v), '-')
    assert.equal(fmtDateTime(v), '-')
  }
  assert.equal(fmtDuration(null), '-')
  assert.equal(fmtNumber(undefined), '-')
  assert.equal(fmtBytes(''), '-')
})

test('fmtRelative 按时间远近换档', () => {
  const now = Date.now()
  assert.equal(fmtRelative(new Date(now - 10_000)), '刚刚')
  assert.equal(fmtRelative(new Date(now - 12 * 60_000)), '12 分钟前')
  // 未来时间不做"xx 前"，退回绝对时间
  assert.match(fmtRelative(new Date(now + 3_600_000)), /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/)
})

test('fmtNumber 千分位，fmtCompact 量级缩写', () => {
  assert.equal(fmtNumber(1234567), '1,234,567')
  assert.equal(fmtCompact(999), '999')
  assert.equal(fmtCompact(1234), '1.2k')
  assert.equal(fmtCompact(1234567), '1.2M')
  assert.equal(fmtCompact(0), '0')
})

test('fmtDuration 分三档，且不产生 1m60s', () => {
  assert.equal(fmtDuration(850), '850ms')
  assert.equal(fmtDuration(3200), '3.2s')
  assert.equal(fmtDuration(80_000), '1m20s')
  // 1m59.6s 的秒位四舍五入到 60 时进位成整分，不能写成 "1m60s"
  assert.equal(fmtDuration(119_600), '2m')
  assert.equal(fmtDuration(-1), '-')
})

test('fmtBytes 按 1024 进制', () => {
  assert.equal(fmtBytes(512), '512 B')
  assert.equal(fmtBytes(1536), '1.5 KB')
  assert.equal(fmtBytes(10 * 1024 * 1024), '10 MB')
})

test('fmtPercent 入参是 0~1 的比值', () => {
  assert.equal(fmtPercent(0.8734), '87%')
  assert.equal(fmtPercent(0.8734, 1), '87.3%')
  assert.equal(fmtPercent(null), '-')
})

test('styleLabel 未知值原样返回', () => {
  assert.equal(styleLabel('vivid'), '生动')
  assert.equal(styleLabel('custom'), 'custom')
  assert.equal(styleLabel(''), '-')
})

import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'

const file = name => readFileSync(new URL('../../dist/schedule/schedule.sdju/' + name, import.meta.url))
const { invoke } = await import('data:text/javascript;base64,' + file('main.js').toString('base64'))
const capability = 'schedule.source@1'
const session = 'sdju.jwgl.session@1'
const operation = 'demo.schedule.read'
const math = { jxb: 'M101', kcmc: '高等数学', xm: '林老师', cdmc: 'A201', xqj: 1, jc: '1-2' }
const english = { jxb: 'E102', kcmc: '大学英语', xm: '陈老师', cdmc: 'B202', xqj: 2, jc: '3-4' }
const term = { xq: '模拟春季学期', kxrq: '2027-02-22', zcs: 18 }
const first = { ...term, zc: 1, kb: [math, english] }
const expected = {
  term: '模拟春季学期', start: '2027-02-22', weeks: 18, week: 1,
  courses: [
    { id: 'M101', name: '高等数学', teacher: '林老师', room: 'A201', day: 1, first: 1, last: 2 },
    { id: 'E102', name: '大学英语', teacher: '陈老师', room: 'B202', day: 2, first: 3, last: 4 },
  ],
}

const input = query => ({ kind: 'call', settings: {}, capability, payload: JSON.stringify(query) })
const run = { kind: 'run', settings: {}, capability: '', payload: '' }

// Check the complete exchange on both success and failure, including no retries after denial.
async function query(data, { week = 1, request = input({ week }), error } = {}) {
  const messages = []
  try {
    const result = await invoke(request, raw => {
      messages.push(JSON.parse(raw))
      const value = typeof data === 'string' || data === null ? data : JSON.stringify(data)
      return JSON.stringify(error ? { ok: false, error } : { ok: true, value })
    })
    return request.kind === 'run' ? result : JSON.parse(result)
  } finally {
    assert.deepEqual(messages, [
      { op: 'query', session, operation, params: JSON.stringify({ week: String(week) }) },
    ])
  }
}

test('只申请模拟课表查询权限，只提供周课表来源', () => {
  const manifest = JSON.parse(file('manifest.json'))
  assert.deepEqual(manifest, {
    format: 5, kind: 'extension', id: 'schedule.sdju', name: '模拟教务课表', version: '1.0.0',
    entry: 'main.js', execution: 'service@1', dependencies: { 'school.sdju': '1.0.0' },
    permissions: ['school.query'], requests: [{ provider: 'school.sdju', session, operation }],
    settings: [], inputs: [], requires: [], provides: [capability],
    samples: [{ capability, preview: manifest.samples[0].preview }],
  })
  assert.match(manifest.samples[0].preview, /模拟账号/)
})

test('仅返回公共字段，按请求换周，同一周重新查询可反映账号变化', async () => {
  const extra = { ...first, private: 'ignore', kb: [{ ...math, notes: 'ignore' }, english] }
  assert.deepEqual(await query(extra), expected)
  const other = { ...math, xqj: 7, jc: '16-16', xm: '', cdmc: '' }
  assert.deepEqual(await query({ ...term, zc: 2, kb: [other] }, { week: 2 }), {
    ...expected, week: 2,
    courses: [{ ...expected.courses[0], teacher: '', room: '', day: 7, first: 16, last: 16 }],
  })
  assert.deepEqual(await query({ ...first, kb: [english] }), { ...expected, courses: [expected.courses[1]] })
  assert.deepEqual(await query({ ...term, zc: 18, kb: [] }, { week: 18 }), { ...expected, week: 18, courses: [] })
})

test('手动运行显示第一周摘要，单节课和空课表可读，仍校验返回的周次', async () => {
  assert.equal(await query(first, { request: run }), [
    '模拟春季学期 · 第 1 周 · 共 2 次课',
    '周一 1–2 节 · 高等数学 · 林老师 · A201',
    '周二 3–4 节 · 大学英语 · 陈老师 · B202',
  ].join('\n'))
  const single = { ...math, xqj: 7, jc: '16-16', xm: '', cdmc: '' }
  assert.match(await query({ ...first, kb: [single] }, { request: run }), /周日 16 节 · 高等数学$/)
  assert.equal(await query({ ...first, kb: [] }, { request: run }), '模拟春季学期 · 第 1 周 · 本周无课')
  await assert.rejects(query({ ...first, zc: 2 }, { request: run }), TypeError)
})

test('无效请求、非来源能力和额外账号字段无法触发查询', async () => {
  const messages = []
  const exchange = message => { messages.push(message); return '{}' }
  const wrong = { ...input({ week: 1 }), capability: 'schedule.service@1' }
  await assert.rejects(invoke(wrong, exchange), { code: 'unsupported_service' })
  for (const data of [{}, null, { week: 1, account: 'other' }, { week: '1' }, { week: 0 }, { week: 1.5 }, { week: 31 }]) {
    await assert.rejects(invoke(input(data), exchange), TypeError)
  }
  assert.deepEqual(messages, [])
})

test('失效会话、超出模拟学期和响应缺失都不返回空课表或旧结果', async () => {
  assert.deepEqual(await query(first), expected)
  await assert.rejects(query(null, { error: 'revoked' }), { code: 'revoked' })
  await assert.rejects(query(null, { week: 19, error: 'denied' }), { code: 'denied' })
  await assert.rejects(query(null), { code: 'missing_reply' })
})

test('拒绝异常节次、混有坏行的课表、无效日期和不匹配的周次', async () => {
  await assert.rejects(query('{'), SyntaxError)
  for (const jc of ['0-1', '1-17', '4-2', '1-2-3', '1–2', ' 1-2', '1-2\n', '1-2节', '01-02', '1', 12, ['1-2']]) {
    await assert.rejects(query({ ...first, kb: [math, { ...english, jc }] }), TypeError)
  }
  for (const change of [
    { zc: 2 }, { zcs: 0 }, { kxrq: '2027-02-23' }, { kb: null }, { kb: [null] }, { kb: [math, math] },
    { kb: [{ ...math, xqj: '1' }] }, { kb: [{ ...math, kcmc: '高数\n' }] }, { kb: [{ ...math, jxb: '' }] },
  ]) {
    await assert.rejects(query({ ...first, ...change }), TypeError)
  }
})

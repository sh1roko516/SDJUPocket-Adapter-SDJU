import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'

const file = name => readFileSync(new URL('../../dist/jwgl/schedule.jwgl/' + name, import.meta.url))
const { invoke } = await import('data:text/javascript;base64,' + file('main.js').toString('base64'))
const capability = 'schedule.source@1'
const session = 'sdju.jwgl.session@1'
const operation = 'jwgl.schedule.read'
const terms = ['2026-2027学年第2学期', '2026-2027学年第1学期']
const first = {
  term: terms[1], terms, start: '2026-09-14', week: 1, weeks: 1, counts: [[1, 0, 0, 0, 0, 0, 0]],
  lessons: [{ context: '测试课', place: 'A001', slot: 1, span: 2, day: 1, extra: 'ignore' }],
  catalog: ['测试课'],
}

async function read(page, query = { week: 1 }) {
  const input = { kind: 'call', settings: {}, capability, payload: JSON.stringify(query) }
  const params = { week: String(query.week), term: query.term ?? '', refresh: query.refresh ? '1' : '0' }
  const result = await invoke(input, raw => {
    assert.deepEqual(JSON.parse(raw), { op: 'query', session, operation, params: JSON.stringify(params) })
    return JSON.stringify({ ok: true, value: JSON.stringify(page) })
  })
  return JSON.parse(result)
}

test('只请求真实教务课表能力，按完整学期标识刷新', async () => {
  const manifest = JSON.parse(file('manifest.json'))
  assert.deepEqual(manifest.permissions, ['school.query'])
  assert.deepEqual(manifest.requests, [{ provider: 'school.sdju', operation, session }])
  assert.deepEqual(manifest.provides, [capability])
  const result = await read(first, { week: 1, term: terms[1], refresh: true })
  assert.deepEqual(result.courses, [
    { id: '1', name: '测试课', room: 'A001', day: 1, first: 1, last: 2, teacher: '' },
  ])
  assert.deepEqual(result.counts, first.counts)
  assert.deepEqual(result.terms, terms)
  assert.deepEqual(result.catalog, first.catalog)
})

test('保留非标准上课时段，拒绝不完整或倒置的时间', async () => {
  const project = data => read({ ...first, lessons: [{ ...first.lessons[0], ...data }] })
  const result = await project({ startTime: '08:15', endTime: '11:20' })
  assert.equal(result.courses[0].startTime, '08:15')
  assert.equal(result.courses[0].endTime, '11:20')
  await assert.rejects(project({ startTime: '08:15' }), TypeError)
  await assert.rejects(project({ startTime: '11:20', endTime: '08:15' }), TypeError)
})

test('整学期课程目录超过容量时保留周课表', async () => {
  const catalog = Array.from({ length: 100 }, (_, i) => '很长的课程名称'.repeat(8) + i)
  const result = await read({ ...first, catalog })
  assert.equal(result.catalog, undefined)
  assert.equal(result.courses[0].name, '测试课')
})

test('拒绝错周、错学期、错误时段和缺失信息', async () => {
  await assert.rejects(read(first, { week: 2 }), TypeError)
  await assert.rejects(read(first, { week: 1, term: terms[0] }), TypeError)
  await assert.rejects(read({ ...first, terms: [] }), TypeError)
  await assert.rejects(read({ ...first, counts: undefined }), TypeError)
  for (const bad of [{ slot: 0 }, { slot: 5, span: 2 }, { span: 0 }, { day: 8 }]) {
    await assert.rejects(read({ ...first, lessons: [{ ...first.lessons[0], ...bad }] }), TypeError)
  }
})

test('保留教务采集时间、教师及满课表，拒绝错误时间和第 36 门', async () => {
  const lessons = Array.from({ length: 35 }, (_, n) => ({
    day: n % 7 + 1, slot: Math.floor(n / 7) + 1, span: 1,
    context: '学期课程'.repeat(6) + n, place: '实验室', teacher: '老师' + n,
  }))
  const full = { ...first, lessons, updatedAt: 1812345678900, counts: [Array(7).fill(5)] }
  const result = await read(full)
  assert.equal(result.updatedAt, full.updatedAt)
  assert.equal(result.courses[34].teacher, '老师34')
  assert.ok(Buffer.byteLength(JSON.stringify(result)) > 4096)
  assert.ok(Buffer.byteLength(JSON.stringify(result)) <= 12288)
  await assert.rejects(read({ ...full, updatedAt: 0 }), TypeError)
  await assert.rejects(read({ ...full, lessons: [...lessons, lessons[0]] }), TypeError)
})

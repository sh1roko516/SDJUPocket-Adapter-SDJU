import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'

const capability = 'academic.source@1'
const session = 'sdju.jwgl.session@1'
const exams = { column: 'exams', group: 0, offset: 0, refresh: false }
const examPage = {
  column: 'exams', group: 0, offset: 0, updatedAt: 1812345678900, cached: true,
  groups: [
    { name: '未结束', count: 1, finished: false, notes: ['携带证件'] },
    { name: '已结束', count: 6, finished: true },
  ],
  rows: [{ title: '示例课程', type: '期末', time: '09:00', place: '示例考场', fields: { 座位: '7' } }],
}
const grades = { column: 'grades', group: 1, offset: 5, refresh: true }
const gradePage = {
  column: 'grades', group: 1, offset: 5, updatedAt: 1812345678900, cached: true, warning: '刷新失败，显示本地记录',
  groups: [
    { name: '示例春季', count: 0, semester: '2', problem: '稍后刷新', gpa: { average: '', count: 0, credits: '0' } },
    { name: '示例秋季', count: 7, semester: '1', gpa: { average: '3.75', count: 6, credits: '12.5' } },
  ],
  rows: [
    { title: '示例课程', score: '90', credits: '2', points: '', passed: true, included: true,
      converted: '3.9', fields: { 课程代码: 'D01', 成绩明细: '示例明细' } },
    { title: '示例课程', score: '70', credits: '2', points: '2.3', passed: null, included: false,
      fields: { 课程代码: 'D01', 修读方式: '重修' } },
  ],
}
const call = query => ({ kind: 'call', settings: {}, capability, payload: JSON.stringify(query) })
const run = { kind: 'run', settings: {}, capability: '', payload: '' }
const ok = value => JSON.stringify({ ok: true, value })

for (const [id, operation] of [['academic.jwgl', 'jwgl.academic.read'], ['academic.sdju', 'demo.academic.read']]) {
  const file = name => readFileSync(new URL(`../../dist/academic/${id}/${name}`, import.meta.url))
  const { invoke } = await import('data:text/javascript;base64,' + file('main.js').toString('base64'))

  test(`${id} 仅使用清单登记的只读操作，保留空列、考试附注、重复课程和整学期 GPA`, async () => {
    const manifest = JSON.parse(file('manifest.json'))
    assert.equal(manifest.id, id)
    assert.deepEqual(manifest.dependencies, { 'school.sdju': '1.0.0' })
    assert.deepEqual(manifest.permissions, ['school.query'])
    assert.deepEqual(manifest.requests, [{ provider: 'school.sdju', operation, session }])
    assert.deepEqual(manifest.provides, [capability])

    for (const [query, reply] of [[exams, examPage], [grades, gradePage], [exams, { ...examPage, groups: [], rows: [] }]]) {
      const calls = []
      const result = await invoke(call(query), raw => {
        calls.push(JSON.parse(raw))
        return ok(JSON.stringify(reply))
      })
      assert.deepEqual(calls, [{ op: 'query', session, operation, params: JSON.stringify({
        column: query.column, group: String(query.group), offset: String(query.offset), refresh: query.refresh ? '1' : '0',
      }) }])
      assert.deepEqual(JSON.parse(result), reply)
    }
  })

  test(`${id} 单独运行只返回场次和缓存状态`, async () => {
    assert.equal(await invoke(run, raw => {
      assert.deepEqual(JSON.parse(JSON.parse(raw).params), { column: 'exams', group: '0', offset: '0', refresh: '0' })
      return ok(JSON.stringify(examPage))
    }), '考试安排 · 共 7 场 · 本地缓存')
  })

  test(`${id} 拒绝调用者指定账号、操作、地址、额外参数和无效游标`, async () => {
    for (const patch of [{ account: 'demo' }, { operation }, { url: 'example' }, { group: '0' }, { offset: -1 }]) {
      await assert.rejects(invoke(call({ ...grades, ...patch }), assert.fail), TypeError)
    }
    await assert.rejects(invoke({ ...call(exams), capability: 'academic.records@1' }, assert.fail),
      { code: 'unsupported_service' })
  })

  test(`${id} 授权失败不回落到其他操作，错误中不包含学校响应`, async () => {
    let calls = 0
    await assert.rejects(invoke(call(exams), () => {
      calls++
      return JSON.stringify({ ok: false, error: 'permission_denied' })
    }), { code: 'permission_denied' })
    assert.equal(calls, 1)
    for (const text of ['invalid raw reply', JSON.stringify(gradePage),
      JSON.stringify({ ...examPage, extra: 'raw reply' }), JSON.stringify({ ...examPage, rows: [] })]) {
      await assert.rejects(invoke(call(exams), () => ok(text)),
        { name: 'TypeError', message: 'Invalid academic records' })
    }
  })
}

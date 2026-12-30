import { definePlugin, serve, type Context } from '@sdjupocket/sdk'
import { scheduleSource, type ScheduleRequest } from '@sdjupocket/sdk/schedule'

function record(value: unknown): asserts value is Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new TypeError('Invalid timetable')
}

function course(row: unknown) {
  record(row)
  const range = typeof row.jc === 'string' && /^([1-9]\d?)-([1-9]\d?)$/.exec(row.jc)
  if (!range) throw new TypeError('Invalid lesson range')
  return {
    id: row.jxb, name: row.kcmc, teacher: row.xm, room: row.cdmc, day: row.xqj,
    first: Number(range[1]), last: Number(range[2]),
  }
}

async function read(ctx: Context, query: ScheduleRequest) {
  const raw = await ctx.session.query('sdju.jwgl.session@1', 'demo.schedule.read', { week: String(query.week) })
  const data: unknown = JSON.parse(raw)
  record(data)
  if (!Array.isArray(data.kb)) throw new TypeError('Missing timetable')
  // Keep only public fields and validate the returned week even for a standalone run.
  return scheduleSource.reply({
    term: data.xq, start: data.kxrq, weeks: data.zcs, week: data.zc,
    courses: data.kb.map(course),
  }, query)
}

export const invoke = definePlugin({
  async run(ctx) {
    const { term, week, courses } = await read(ctx, { week: 1 })
    const heading = `${term} · 第 ${week} 周`
    if (!courses.length) return heading + ' · 本周无课'
    const lines = courses.map(({ day, first, last, name, teacher, room }) => {
      const period = first === last ? String(first) : `${first}–${last}`
      const when = `周${'一二三四五六日'[day - 1]} ${period} 节`
      return [when, name, teacher, room].filter(Boolean).join(' · ')
    })
    return [heading + ` · 共 ${courses.length} 次课`, ...lines].join('\n')
  },
  call(ctx, request) {
    return serve(scheduleSource, request, query => read(ctx, query))
  },
})

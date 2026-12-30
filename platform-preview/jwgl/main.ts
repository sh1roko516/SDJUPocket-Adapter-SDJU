import { definePlugin, serve, type Context } from '@sdjupocket/sdk'
import { scheduleSource, type ScheduleRequest } from '@sdjupocket/sdk/schedule'

function record(value: unknown): asserts value is Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new TypeError('Invalid timetable')
}

// The trusted school bridge returns a projection of one week. The EAMS response and
// session stay in the host. Never forward unknown fields from the projection.
async function read(ctx: Context, query: ScheduleRequest) {
  const text = await ctx.session.query('sdju.jwgl.session@1', 'jwgl.schedule.read', {
    week: String(query.week), term: query.term ?? '', refresh: query.refresh ? '1' : '0',
  })
  const page: unknown = JSON.parse(text)
  record(page)
  if (!Array.isArray(page.lessons) || !Array.isArray(page.terms) || !Array.isArray(page.counts)) {
    throw new TypeError('Missing timetable')
  }
  const courses = page.lessons.map((row: unknown, id) => {
    record(row)
    const { day, slot, span, context, place } = row
    if (typeof slot !== 'number' || typeof span !== 'number' || !Number.isInteger(span) ||
      span < 1 || slot + span > 6) throw new TypeError('Invalid slot')
    const time = row.startTime === undefined && row.endTime === undefined ? {} :
      { startTime: row.startTime, endTime: row.endTime }
    return { id: String(id + 1), name: context, room: place, day, first: slot, last: slot + span - 1,
      teacher: row.teacher === undefined ? '' : row.teacher, ...time }
  })
  const summary = {
    term: page.term, start: page.start, weeks: page.weeks, week: page.week, courses,
    terms: page.terms, counts: page.counts,
    ...(page.updatedAt === undefined ? {} : { updatedAt: page.updatedAt }),
  }
  // Prefer a readable week when the optional semester-wide catalog exceeds the
  // service budget or uses a name outside the supported label format.
  if (Array.isArray(page.catalog)) {
    try { return scheduleSource.reply({ ...summary, catalog: page.catalog }, query) }
    catch (error) { if (!(error instanceof TypeError)) throw error }
  }
  return scheduleSource.reply(summary, query)
}

export const invoke = definePlugin({
  async run(ctx) {
    const { term, week, courses } = await read(ctx, { week: 1 })
    return `${term} · 第 ${week} 周 · 共 ${courses.length} 次课`
  },
  call(ctx, request) {
    return serve(scheduleSource, request, query => read(ctx, query))
  },
})

import { definePlugin, serve, type Context } from '@sdjupocket/sdk'
import { academicSource, type AcademicRequest } from '@sdjupocket/sdk/academic'

// Bind each bundle to its own manifest operation. A caller cannot switch accounts,
// choose an endpoint or fall back to a different school operation.
export function createSource(operation: 'jwgl.academic.read' | 'demo.academic.read') {
  async function read(ctx: Context, query: AcademicRequest) {
    const text = await ctx.session.query('sdju.jwgl.session@1', operation, {
      column: query.column, group: String(query.group), offset: String(query.offset),
      refresh: query.refresh ? '1' : '0',
    })
    let page: unknown
    // JSON syntax errors can include fragments of the student's records.
    try { page = JSON.parse(text) } catch { throw new TypeError('Invalid academic records') }
    return academicSource.reply(page, query)
  }

  return definePlugin({
    async run(ctx) {
      const page = await read(ctx, { column: 'exams', group: 0, offset: 0, refresh: false })
      const total = page.groups.reduce((count, item) => count + item.count, 0)
      return `考试安排 · 共 ${total} 场${page.cached ? ' · 本地缓存' : ''}`
    },
    call(ctx, request) {
      return serve(academicSource, request, query => read(ctx, query))
    },
  })
}

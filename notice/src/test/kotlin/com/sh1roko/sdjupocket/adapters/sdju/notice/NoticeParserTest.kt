package com.sh1roko.sdjupocket.adapters.sdju.notice

import com.sh1roko.sdjupocket.contracts.notice.Headline
import com.sh1roko.sdjupocket.contracts.notice.NoticeCategory
import com.sh1roko.sdjupocket.contracts.notice.NoticeError
import com.sh1roko.sdjupocket.contracts.notice.NoticeResource
import com.sh1roko.sdjupocket.contracts.notice.NoticeResourceKind
import com.sh1roko.sdjupocket.contracts.notice.append
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class NoticeParserTest {
    private fun page(html: String, url: String = SdjuNoticeDirectory.categoryUrl(NoticeCategory.School)) =
        SdjuNoticePage(url, html)

    private fun row(title: String, date: String, href: String = "/2026/a/page.htm") = """
        <li class="news n1">
            <div class="news_meta">$date</div>
            <div class="news_title"><a href="$href" title="$title">短标题…</a></div>
        </li>
    """

    @Test fun publicListUsesFullTitlesAndDoesNotMixTheOtherColumn() {
        val splitDate = """<span class="news_year">2026</span><span class="news_day">02.03</span>"""
        val first = row("测试公告 &amp; 附件", splitDate)
        val second = row("链接", "2026-02-01", "/_redirect?articleId=1")
        val other = row("其他栏目", "2026-01-01", "/other")
        val html = """
            <div class="col_news_list">
                <ul class="news_list">$first $first $second</ul>
                <ul class="wp_paging"><li><a class="next" href="/xwgg/list2.htm">下一页</a></li></ul>
            </div>
            <ul class="news_list">$other</ul>
        """
        val result = NoticeParser.published(page(html), NoticeCategory.School)
        assertEquals(listOf("测试公告 & 附件", "链接"), result.items.map { it.title })
        assertEquals("2026-02-03", result.items.first().date)
        assertEquals("https://www.sdju.edu.cn/xwgg/list2.htm", result.next)
        assertEquals("2026-02-01", result.items.last().date)
        assertNull(result.append(result).next)
    }

    @Test fun articlePreservesRichContentAndResolvesFilesWithoutExecutingScripts() {
        val item = Headline("列表标题", "昨天", "https://www.sdju.edu.cn/a/page.htm")
        val html = """
            <h1 class="arti_title">完整标题</h1><span class="arti_update">发布时间</span>
            <div class="wp_articlecontent">
              <p onclick="test()">正文</p><img src="../a.jpg" onerror="bad()">
              <script>alert(1)</script><iframe src="https://example.com"></iframe>
              <table><tr><td colspan="2">单元格</td></tr></table>
              <span pdfsrc="/upload/test.pdf"></span><a href="../doc.docx">文件</a>
              <a href="javascript:bad()">保留文字</a>
            </div><p>其他内容</p>
        """
        val resources = mutableMapOf<String, Pair<NoticeResourceKind, NoticeResource>>()
        val result = NoticeParser.article(page(html, item.url), item) { url, kind ->
            val handle = NoticeResource { error("Parsing must not load attachments") }
            resources[url] = kind to handle
            handle
        }
        assertEquals("完整标题", result.heading)
        assertEquals("发布时间", result.meta)
        val pdf = resources.getValue("https://www.sdju.edu.cn/upload/test.pdf")
        val image = resources.getValue("https://www.sdju.edu.cn/a.jpg")
        assertEquals(NoticeResourceKind.Pdf, pdf.first)
        assertSame(pdf.second, result.pdf)
        assertEquals(NoticeResourceKind.Image, image.first)
        assertSame(image.second, result.images["https://reader.invalid/img/0"])
        assertEquals("https://www.sdju.edu.cn/doc.docx", result.links["https://reader.invalid/link/0"])
        listOf("正文", "https://reader.invalid/img/0", "<table", "单元格", "https://reader.invalid/link/0", "保留文字")
            .forEach { assertTrue(it, result.body.contains(it)) }
        listOf("javascript:", "onclick", "onerror", "iframe", "alert", "其他内容", "sdju.edu.cn", "test.pdf")
            .forEach { assertFalse(it, result.body.contains(it)) }
    }

    @Test fun resourceHandlesAreLocalToTheArticleAndIgnoreUntrustedTargets() {
        val item = Headline("公告", "", "https://www.sdju.edu.cn/a/page.htm")
        val html = """
            <div class="wp_articlecontent">
              <img data-src="/ok.jpg" src="/blank.png"><img src="/ok.jpg">
              <img src="https://reader.invalid/img/0"><img src="https://cdn.example.org/other.png">
              <span pdfsrc="https://www.sdju.edu.cn:8443/file.pdf"></span>
              <a href="https://u@example.org/file">外部文件</a>
              <a href="?ticket=example">非法链接</a>
              <a href="https://reader.invalid/link/0">自造引用</a>
              <a href="https://example.org/read">正常链接</a>
            </div>
        """
        val registered = mutableListOf<String>()
        val result = NoticeParser.article(page(html, item.url), item) { url, _ ->
            registered += url
            NoticeResource { error("Unexpected read") }
        }
        assertEquals(listOf("https://www.sdju.edu.cn/ok.jpg"), registered)
        assertEquals(1, result.images.size)
        assertNull(result.pdf)
        assertEquals(listOf("https://example.org/read"), result.links.values.toList())
        assertFalse(result.body.contains("ticket"))
        assertFalse(result.body.contains("ok.jpg"))
        assertTrue(result.body.contains("非法链接"))
    }

    @Test fun portalUsesZeroBasedPagesAndConvertsTimestampsInShanghai() {
        val portal = page("""<script>var test={"portalContext":{"site":"sample"}}</script>""", SdjuNoticeDirectory.categoryUrl(NoticeCategory.Campus))
        val endpoint = NoticeParser.campusEndpoint(portal, 0).toHttpUrl()
        assertEquals("0", endpoint.queryParameter("beginIndex"))
        assertEquals("50", endpoint.queryParameter("columnId"))
        assertEquals("sample", endpoint.queryParameter("_p"))
        val data = """{"data":{"count":9,"articles":[{"title":"<b>通知</b>","publishOrgName":"测试部门",
            "publishTimestamp":1735660800000,"articleUrl":"http://mnews.sdju.edu.cn/_s2/one/page.psp"}]}}"""
        val rows = NoticeParser.campus("notice($data);", 0)
        assertEquals("1", rows.next)
        assertNull(NoticeParser.campus(data, 1).next)
        assertEquals(Headline("通知", "2025-01-01", "https://mnews.sdju.edu.cn/_s2/one/page.psp", "测试部门"), rows.items.single())
    }

    @Test fun rejectLoginPagesAndNonSchoolLinksInsteadOfReplacingCache() {
        assertThrows(NoticeError::class.java) { NoticeParser.published(page("<form>登录</form>"), NoticeCategory.School) }
        assertThrows(NoticeError::class.java) { NoticeParser.campusEndpoint(page("登录"), 0) }
        val invalid = row("外部链接", "", "https://www.sdju.edu.cn.example.org/path")
        assertThrows(NoticeError::class.java) {
            NoticeParser.published(page("""<div class="col_news_list"><ul class="news_list">$invalid</ul></div>"""), NoticeCategory.School)
        }
        assertFalse("https://u@ehall.sdju.edu.cn/".toHttpUrl().isNoticeIndexUrl())
        assertFalse("http://www.sdju.edu.cn/".toHttpUrl().isNoticeIndexUrl())
    }

    @Test fun indexAndExternalLinksCannotCarryAuthenticationParameters() {
        val base = "https://www.sdju.edu.cn/a/page.htm"
        assertTrue("$base?articleId=1".toHttpUrl().isNoticeIndexUrl())
        listOf("?ticket=example", "?p=1&ToKeN=example", "#access_token=example", ";jsessionid=example")
            .forEach { assertFalse((base + it).toHttpUrl().isNoticeIndexUrl()) }
    }

    @Test fun campusReaderCountsOnlyStructuralNestingAndRejectsMalformedInput() {
        val empty = """"data":{"count":0,"articles":[]}"""
        // Quotes, structural characters and URL punctuation in strings must not affect depth.
        val escaped = """{"message":"\"https://example.org/a#b;[{:}\"",$empty}"""
        assertTrue(NoticeParser.campus(escaped, 0).items.isEmpty())
        fun nested(levels: Int) = """{$empty,"other":${"[".repeat(levels)}0${"]".repeat(levels)}}"""
        assertTrue(NoticeParser.campus(nested(15), 0).items.isEmpty())
        for (bad in listOf(nested(16), """{$empty,"other":{"a":1,"\u0061":2}}""", "{$empty}{}")) {
            val error = assertThrows(NoticeError::class.java) { NoticeParser.campus(bad, 0) }
            assertNull(error.cause)
            assertNull(error.message)
        }
    }

    @Test fun onlyVerifiedEmptyCampusResponsesCanClearTheList() {
        val empty = """{"data":{"count":0,"articles":[]}}"""
        val page = NoticeParser.campus(empty, 0)
        assertTrue(page.items.isEmpty())
        assertNull(page.next)
        for (count in listOf(1, -1)) {
            assertThrows(NoticeError::class.java) { NoticeParser.campus(empty.replace("0", count.toString()), 0) }
        }
        val malformed = """{"data":{"count":0,"articles":[{"title":"x","articleUrl":"invalid"}]}}"""
        assertThrows(NoticeError::class.java) { NoticeParser.campus(malformed, 0) }
    }
}

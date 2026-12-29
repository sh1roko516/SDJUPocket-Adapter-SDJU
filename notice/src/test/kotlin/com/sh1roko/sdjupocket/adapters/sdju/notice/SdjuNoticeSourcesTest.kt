package com.sh1roko.sdjupocket.adapters.sdju.notice

import com.sh1roko.sdjupocket.contracts.notice.Headline
import com.sh1roko.sdjupocket.contracts.notice.NoticeBytes
import com.sh1roko.sdjupocket.contracts.notice.NoticeCategory
import com.sh1roko.sdjupocket.contracts.notice.NoticeError
import com.sh1roko.sdjupocket.contracts.notice.NoticeResource
import com.sh1roko.sdjupocket.contracts.notice.NoticeResourceKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SdjuNoticeSourcesTest {
    private val directory = SdjuNoticeDirectory
    private val school = "https://www.sdju.edu.cn/xwgg/list.htm"
    private val week = "https://www.sdju.edu.cn/yzap/list.htm"
    private val campus = NoticeCategory.Campus
    private fun list(next: String) = """
        <div class="col_news_list">
          <ul class="news_list"><li class="news">
            <div class="news_title"><a href="/a/page.htm">通知</a></div>
            <div class="news_meta">2026-05-02</div>
          </li></ul>
          <div class="wp_paging"><a class="next" href="$next">下一页</a></div>
        </div>
    """

    private class Session(val load: (String, Boolean) -> SdjuNoticePage) : SdjuNoticeSession {
        val calls = mutableListOf<Pair<String, Boolean>>()
        val downloads = mutableListOf<Pair<String, NoticeResourceKind>>()

        override suspend fun page(address: String, publicOnly: Boolean): SdjuNoticePage {
            calls += address to publicOnly
            return load(address, publicOnly)
        }

        override fun resource(address: String, kind: NoticeResourceKind) = NoticeResource {
            downloads += address to kind
            NoticeBytes(byteArrayOf(), "image/png")
        }
    }

    @Test fun publicPaginationOnlyFollowsTheSameColumnAndForwardPages() = runBlocking {
        val session = Session { url, anonymous ->
            assertTrue(anonymous)
            SdjuNoticePage(url, list(if (url == school) "list2.htm" else "/xwgg/list2.htm"))
        }
        val source = SdjuPublicNotices(session)
        val page = source.list(NoticeCategory.School, null)
        val second = "https://www.sdju.edu.cn/xwgg/list2.htm"
        assertEquals(second, page.next)
        assertNull(source.list(NoticeCategory.School, page.next).next)
        assertNull(source.list(NoticeCategory.Week, null).next)
        for (invalid in listOf(week, second, "$second?ticket=example", "https://ehall.sdju.edu.cn/a", "2")) {
            val error = runCatching { source.list(NoticeCategory.Week, invalid) }.exceptionOrNull()
            assertTrue(error is NoticeError)
        }
        assertEquals(listOf(school, second, week), session.calls.map { it.first })
    }

    @Test fun publicRedirectCannotSubstituteAnotherColumnOrPage() = runBlocking {
        for (wrong in listOf(school, "https://www.sdju.edu.cn/yzap/list4.htm", "https://ehall.sdju.edu.cn/a")) {
            val source = SdjuPublicNotices(Session { _, _ -> SdjuNoticePage(wrong, list("list2.htm")) })
            assertTrue(runCatching { source.list(NoticeCategory.Week, null) }.exceptionOrNull() is NoticeError)
        }
    }

    @Test fun protectedPortalAndDataUseTheSameSessionWithoutExecutingCallbacks() = runBlocking {
        val portal = directory.categoryUrl(campus)
        val session = Session { url, anonymous ->
            assertFalse(anonymous)
            if (url == portal) {
                SdjuNoticePage(url, """{"site":"test-campus"}""")
            } else {
                val endpoint = url.toHttpUrl()
                assertEquals("test-campus", endpoint.queryParameter("_p"))
                assertEquals("8", endpoint.queryParameter("pageSize"))
                val index = endpoint.queryParameter("beginIndex")
                SdjuNoticePage(url, """notice({"data":{"count":"9","articles":[{"title":"通知 $index",
                    "publishOrgName":null,"articleUrl":"https://mnews.sdju.edu.cn/$index"}]}});""")
            }
        }
        val source = SdjuCampusNotices(session)
        val first = source.list(campus, null)
        assertEquals("1", first.next)
        assertEquals("", first.items.single().source)
        val second = source.list(campus, first.next)
        assertEquals("通知 1", second.items.single().title)
        assertNull(second.next)
        for (cursor in listOf("0", "-1", "+1", "01", "268435456", "2147483647", school)) {
            assertTrue(runCatching { source.list(campus, cursor) }.exceptionOrNull() is NoticeError)
        }
        assertEquals(4, session.calls.size)
    }

    @Test fun invalidResponsesCannotOverwriteAStoredListWithAnEmptyResult() = runBlocking {
        val empty = """{"data":{"count":0,"articles":[]}}"""
        val invalid = listOf("0.1", "-0.5", "4294967296", "null", "false", "\"\"").map { empty.replace("0", it) } +
            listOf(
                empty.replace("\"data\"", "\"success\":false,\"data\""),
                """{"data":{"count":1,"articles":[{"title":null,"articleUrl":"$school"}]}}""",
                """{"data":{"count":1,"count":0,"articles":[]}}""",
                """{"data":{"count":1,"c\u006funt":0,"articles":[]}}""",
                """{"data":{"count":0,"articles":[]},"extra":""" + "[".repeat(10000) + "]".repeat(10000) + "}",
                "other($empty);", "notice($empty);more", "$empty{}", "invalid-secret",
            )
        for (text in invalid) {
            val session = Session { url, _ ->
                SdjuNoticePage(url, if (url == directory.categoryUrl(campus)) """{"site":"test"}""" else text)
            }
            val failure = runCatching { SdjuCampusNotices(session).list(campus, null) }.exceptionOrNull()
            assertTrue(failure is NoticeError)
            assertNull(failure?.cause)
            assertNull(failure?.message)
        }
    }

    @Test fun explicitArticleUsesItsFinalBaseAndBindsResourcesOnlyOnDemand() = runBlocking {
        val session = Session { _, _ ->
            SdjuNoticePage("https://ehall.sdju.edu.cn/current/news.htm", """
                <div class="wp_articlecontent">
                  文字<img src="ok.png"><img src="?ticket=hidden">
                  <span pdfsrc="?sessionid=hidden"></span><a href="other.htm">附件</a>
                </div>""")
        }
        val source = SdjuPublicNotices(session)
        val item = Headline("标题", "", "https://www.sdju.edu.cn/_redirect?articleId=1")
        val article = source.article(item)
        assertEquals(listOf(item.url to false), session.calls)
        assertNull(article.pdf)
        assertEquals("https://ehall.sdju.edu.cn/current/other.htm", article.links.values.single())
        assertTrue(session.downloads.isEmpty())
        article.images.values.single().read()
        assertEquals("https://ehall.sdju.edu.cn/current/ok.png" to NoticeResourceKind.Image, session.downloads.single())
        val invalid = item.copy(url = "https://www.sdju.edu.cn/?ticket=example")
        assertTrue(runCatching { source.article(invalid) }.exceptionOrNull() is NoticeError)
        assertEquals(1, session.calls.size)
    }

    @Test fun cancellationIsNotTurnedIntoAParseFailure() = runBlocking {
        val session = Session { _, _ -> throw CancellationException("revoked") }
        val error = runCatching { SdjuCampusNotices(session).list(campus, null) }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(1, session.calls.size)
    }
}

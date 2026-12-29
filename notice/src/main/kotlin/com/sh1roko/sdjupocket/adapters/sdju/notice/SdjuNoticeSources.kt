package com.sh1roko.sdjupocket.adapters.sdju.notice

import com.sh1roko.sdjupocket.contracts.notice.Article
import com.sh1roko.sdjupocket.contracts.notice.CampusNoticeSource
import com.sh1roko.sdjupocket.contracts.notice.Headline
import com.sh1roko.sdjupocket.contracts.notice.NoticeCategory
import com.sh1roko.sdjupocket.contracts.notice.NoticeError
import com.sh1roko.sdjupocket.contracts.notice.NoticeList
import com.sh1roko.sdjupocket.contracts.notice.NoticeResource
import com.sh1roko.sdjupocket.contracts.notice.NoticeResourceKind
import com.sh1roko.sdjupocket.contracts.notice.PublicNoticeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Final base address and bounded response text only. Never expose cookies or login redirects. */
class SdjuNoticePage(val address: String, val body: String) {
    internal val url = address.toHttpUrlOrNull()?.takeIf { it.isNoticeIndexUrl() }
        ?: throw NoticeError("该通知地址已失效")
}

/** The host checks every redirect, owns authentication and binds lazy resources to this account. */
interface SdjuNoticeSession {
    suspend fun page(address: String, publicOnly: Boolean): SdjuNoticePage
    fun resource(address: String, kind: NoticeResourceKind): NoticeResource
}

class SdjuPublicNotices(private val session: SdjuNoticeSession) : PublicNoticeSource {
    override suspend fun list(category: NoticeCategory, cursor: String?): NoticeList = withContext(Dispatchers.IO) {
        require(category != NoticeCategory.Campus)
        if (cursor != null && !SdjuNoticeDirectory.acceptsCursor(category, cursor)) throw NoticeError("该栏目地址已失效")
        val address = cursor ?: SdjuNoticeDirectory.categoryUrl(category)
        val page = session.page(address, publicOnly = true)
        ensureActive()
        if (SdjuNoticeDirectory.publicPage(category, page.address) != SdjuNoticeDirectory.publicPage(category, address)) {
            throw NoticeError("该栏目地址已失效")
        }
        NoticeParser.published(page, category)
    }

    override suspend fun article(item: Headline) = session.readArticle(item)
}

class SdjuCampusNotices(private val session: SdjuNoticeSession) : CampusNoticeSource {
    override suspend fun list(category: NoticeCategory, cursor: String?): NoticeList = withContext(Dispatchers.IO) {
        require(category == NoticeCategory.Campus)
        if (cursor != null && !SdjuNoticeDirectory.acceptsCursor(category, cursor)) throw NoticeError("该栏目页码已失效")
        val index = cursor?.toInt() ?: 0
        val portal = session.page(SdjuNoticeDirectory.categoryUrl(category), publicOnly = false)
        ensureActive()
        val endpoint = NoticeParser.campusEndpoint(portal, index)
        val page = session.page(endpoint, publicOnly = false)
        ensureActive()
        NoticeParser.campus(page.body, index)
    }

    override suspend fun article(item: Headline) = session.readArticle(item)
}

private suspend fun SdjuNoticeSession.readArticle(item: Headline): Article = withContext(Dispatchers.IO) {
    if (!SdjuNoticeDirectory.acceptsHeadline(item.url)) throw NoticeError("该通知地址已失效")
    // An explicit tap can select a protected article via the public site's /_redirect.
    val page = page(item.url, publicOnly = false)
    ensureActive()
    NoticeParser.article(page, item, ::resource)
}

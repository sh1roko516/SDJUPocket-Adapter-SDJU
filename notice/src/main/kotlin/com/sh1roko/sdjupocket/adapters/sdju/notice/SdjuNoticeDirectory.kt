package com.sh1roko.sdjupocket.adapters.sdju.notice

import com.sh1roko.sdjupocket.contracts.notice.NoticeCategory
import com.sh1roko.sdjupocket.contracts.notice.NoticeDirectory
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object SdjuNoticeDirectory : NoticeDirectory {
    const val PUBLIC = "www.sdju.edu.cn"
    const val HALL = "ehall.sdju.edu.cn"
    const val NEWS = "mnews.sdju.edu.cn"

    override fun categoryUrl(category: NoticeCategory): String = when (category) {
        NoticeCategory.School -> "https://$PUBLIC/xwgg/list.htm"
        NoticeCategory.Week -> "https://$PUBLIC/yzap/list.htm"
        NoticeCategory.Campus -> "https://$HALL/_s2/students_zx/main.psp?title=%E6%A0%A1%E5%86%85%E9%80%9A%E7%9F%A5&siteid=2&columnid=50"
    }

    override fun acceptsHeadline(address: String) = address.toHttpUrlOrNull()?.isNoticeIndexUrl() == true
    override fun canOpen(address: String) = address.toHttpUrlOrNull()?.canPublish() == true

    override fun acceptsCursor(category: NoticeCategory, cursor: String): Boolean {
        if (category == NoticeCategory.Campus) {
            val page = cursor.toIntOrNull() ?: return false
            return page > 0 && page.toString() == cursor && page.toLong() * CAMPUS_PAGE_SIZE < Int.MAX_VALUE
        }
        return publicPage(category, cursor)?.let { it > 1 } == true
    }

    private val listPath = Regex("""/(xwgg|yzap)/list([1-9][0-9]*)?\.htm""")

    internal fun publicPage(category: NoticeCategory, address: String): Int? {
        val url = address.toHttpUrlOrNull() ?: return null
        if (!url.isNoticeIndexUrl() || url.host != PUBLIC || url.query != null || url.fragment != null) return null
        val match = listPath.matchEntire(url.encodedPath) ?: return null
        val column = when (category) {
            NoticeCategory.School -> "xwgg"
            NoticeCategory.Week -> "yzap"
            NoticeCategory.Campus -> return null
        }
        if (match.groupValues[1] != column) return null
        return match.groupValues[2].ifEmpty { "1" }.toIntOrNull()
    }
}

internal const val CAMPUS_PAGE_SIZE = 8

// The authenticated request chain may carry tickets. Its addresses must never become index or browser links.
private val authField = Regex(
    """(?:^|[?&#;])(?:ticket|(?:access_|refresh_|id_)?token|password|authorization|cookie|j?sessionid|samlresponse)=""",
    RegexOption.IGNORE_CASE,
)

internal fun HttpUrl.canPublish(): Boolean =
    username.isEmpty() && password.isEmpty() && host != "reader.invalid" &&
        !authField.containsMatchIn(query.orEmpty()) && !authField.containsMatchIn(fragment.orEmpty()) &&
        pathSegments.none { authField.containsMatchIn(it) }

internal fun HttpUrl.isNoticeIndexUrl(): Boolean = isHttps && port == 443 && canPublish() &&
    (host == SdjuNoticeDirectory.PUBLIC || host == SdjuNoticeDirectory.HALL || host == SdjuNoticeDirectory.NEWS)

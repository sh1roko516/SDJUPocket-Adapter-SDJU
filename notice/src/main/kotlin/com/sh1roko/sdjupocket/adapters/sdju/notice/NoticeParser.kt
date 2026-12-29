package com.sh1roko.sdjupocket.adapters.sdju.notice

import com.sh1roko.sdjupocket.contracts.notice.Article
import com.sh1roko.sdjupocket.contracts.notice.Headline
import com.sh1roko.sdjupocket.contracts.notice.NoticeCategory
import com.sh1roko.sdjupocket.contracts.notice.NoticeError
import com.sh1roko.sdjupocket.contracts.notice.NoticeList
import com.sh1roko.sdjupocket.contracts.notice.NoticeResource
import com.sh1roko.sdjupocket.contracts.notice.NoticeResourceKind
import com.sh1roko.sdjupocket.core.common.boundedJsonObject
import java.time.Instant
import java.time.ZoneId
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.jsoup.Jsoup
import org.jsoup.safety.Safelist

internal object NoticeParser {
    fun published(page: SdjuNoticePage, category: NoticeCategory): NoticeList {
        val current = SdjuNoticeDirectory.publicPage(category, page.address) ?: throw NoticeError("该栏目地址已失效")
        val doc = Jsoup.parse(page.body, page.url.toString())
        // The home page template contains a second, unrelated news list in the sidebar.
        val list = doc.selectFirst(".col_news_list .news_list") ?: throw NoticeError("暂时无法读取该栏目")
        val items = list.select("li.news").mapNotNull { row ->
            val a = row.selectFirst(".news_title a[href]") ?: return@mapNotNull null
            val title = a.attr("title").trim().ifEmpty { a.text() }
            val url = a.attr("href").takeIf { it.isNotBlank() }?.let(page.url::resolve)?.takeIf { it.isNoticeIndexUrl() } ?: return@mapNotNull null
            val year = row.selectFirst(".news_year")?.text()
            val date = if (year != null) year + "-" + row.select(".news_day").text().replace('.', '-')
                else row.select(".news_meta").text()
            if (title.isBlank()) null else Headline(title, date, url.toString())
        }.distinctBy { it.url }
        if (items.isEmpty()) throw NoticeError("暂时无法读取该栏目")
        val next = doc.selectFirst(".col_news_list .wp_paging a.next[href]")?.attr("href")
            ?.takeIf { it.isNotBlank() }?.let(page.url::resolve)?.takeIf {
                (SdjuNoticeDirectory.publicPage(category, it.toString()) ?: 0) > current
            }
        return NoticeList(items, next?.toString())
    }

    private val insecureNewsPrefix = Regex("""^http://mnews\.sdju\.edu\.cn/""")
    private val sitePattern = Regex("""["']site["']\s*:\s*["']([A-Za-z0-9_.-]{1,128})["']""")

    fun campusEndpoint(portal: SdjuNoticePage, index: Int): String {
        val site = sitePattern.find(portal.body)?.groupValues?.get(1)
            ?: throw NoticeError("校园门户未返回栏目配置，请稍后重试")
        // The student portal uses a zero-based page index, not a row offset.
        return "https://mnews.sdju.edu.cn/mobile/getPortalArticleList16.rst?checkpm=0&_p=" + site +
            "&beginIndex=" + index + "&pageSize=$CAMPUS_PAGE_SIZE&siteId=2&columnId=50&title=&publishOrgName=" +
            "&beginTime=&endTime=&callback=notice"
    }

    fun campus(body: String, index: Int): NoticeList = try {
        parseCampus(body, index)
    } catch (_: JSONException) {
        // Some platform implementations include the full response in their exception message.
        throw NoticeError("暂时无法解析校内通知")
    } catch (_: IllegalArgumentException) {
        throw NoticeError("暂时无法解析校内通知")
    }

    private fun parseCampus(body: String, index: Int): NoticeList {
        val text = body.trim().removeSuffix(";").trim()
        val json = if (text.startsWith("notice(") && text.endsWith(")")) text.substring(7, text.lastIndex) else text
        val root = boundedJsonObject(json, maxDepth = 16)
        val succeeded = root.opt("success")?.toString()
        if (succeeded != null && succeeded != "1" && !succeeded.equals("true", true)) {
            throw NoticeError("暂时无法解析校内通知")
        }
        val data = root.getJSONObject("data")
        val rows = data.getJSONArray("articles")
        // getInt truncates fractions and wraps large counts on some Android versions.
        val count = data.get("count").toString()
        val total = count.toIntOrNull()?.takeIf { it >= 0 && it.toString() == count }
            ?: throw NoticeError("暂时无法解析校内通知")
        val items = (0 until rows.length()).mapNotNull {
            val row = rows.getJSONObject(it)
            val title = Jsoup.parseBodyFragment(row.opt("title") as? String ?: return@mapNotNull null).text()
            val raw = row.opt("articleUrl") as? String ?: return@mapNotNull null
            val url = raw.replaceFirst(insecureNewsPrefix, "https://mnews.sdju.edu.cn/")
                .toHttpUrlOrNull()?.takeIf { it.isNoticeIndexUrl() } ?: return@mapNotNull null
            val time = row.optLong("publishTimestamp")
            val day = if (time > 0) Instant.ofEpochMilli(time).atZone(ZoneId.of("Asia/Shanghai")).toLocalDate().toString() else ""
            if (title.isBlank()) null else Headline(title, day, url.toString(), (row.opt("publishOrgName") as? String).orEmpty())
        }.distinctBy { it.url }
        if (total < rows.length() || (items.isEmpty() && (total > 0 || index != 0))) {
            throw NoticeError("暂时无法解析校内通知")
        }
        return NoticeList(items, if ((index + 1L) * CAMPUS_PAGE_SIZE < total) (index + 1).toString() else null)
    }

    fun article(
        page: SdjuNoticePage,
        item: Headline,
        resource: (String, NoticeResourceKind) -> NoticeResource,
    ): Article {
        val doc = Jsoup.parse(page.body, page.url.toString())
        val content = doc.selectFirst(".wp_articlecontent") ?: throw NoticeError("此通知暂时无法解析，请查看原文")
        val heading = doc.selectFirst(".arti_title, .arti_title1")?.text().orEmpty().ifBlank { item.title }
        val meta = doc.select(".arti_publisher, .arti_update").eachText().joinToString(" · ")
            .ifBlank { listOf(item.source, item.date).filter(String::isNotEmpty).joinToString(" · ") }
        content.select("script, style, .sudy-attachment-icon").remove()
        val pdf = content.select("[pdfsrc]").asSequence().filter { it.attr("pdfsrc").isNotBlank() }
            .mapNotNull { page.url.resolve(it.attr("pdfsrc"))?.toString() }
            .firstOrNull { it.toHttpUrlOrNull()?.isNoticeIndexUrl() == true }
            ?.let { resource(it, NoticeResourceKind.Pdf) }
        val images = mutableMapOf<String, NoticeResource>()
        val imageKeys = mutableMapOf<String, String>()
        for (image in content.select("img")) {
            val url = sequenceOf("data-original", "data-src", "src")
                .filter { image.attr(it).isNotBlank() }.mapNotNull { page.url.resolve(image.attr(it))?.toString() }
                .firstOrNull { it.toHttpUrlOrNull()?.isNoticeIndexUrl() == true }
            if (url == null) {
                image.remove()
                continue
            }
            val key = imageKeys.getOrPut(url) {
                val address = "https://reader.invalid/img/${images.size}"
                images[address] = resource(url, NoticeResourceKind.Image)
                address
            }
            image.attr("src", key)
        }
        val links = mutableMapOf<String, String>()
        for (anchor in content.select("a[href]")) {
            // Resolve the raw attribute before sanitizing. Jsoup can drop userinfo from absUrl.
            val target = anchor.attr("href").takeIf { it.isNotBlank() }?.let(page.url::resolve)
            if (target == null || !target.canPublish()) {
                anchor.unwrap()
                continue
            }
            val key = "https://reader.invalid/link/${links.size}"
            links[key] = target.toString()
            anchor.attr("href", key)
        }
        if (content.text().isBlank() && content.select("img, a[href]").isEmpty() && pdf == null) {
            throw NoticeError("未能读取正文，请查看原文")
        }
        val html = Jsoup.clean(content.html(), "https://reader.invalid/", Safelist.basicWithImages()
            .addTags("table", "thead", "tbody", "tfoot", "tr", "th", "td", "div", "h1", "h2", "h3", "h4", "hr", "sup", "sub")
            .addAttributes("th", "colspan", "rowspan").addAttributes("td", "colspan", "rowspan")
            .removeAttributes("blockquote", "cite").removeAttributes("q", "cite")
            .removeAttributes("img", "width", "height"))
        return Article(heading, meta, html, pdf, images.toMap(), links.toMap())
    }
}

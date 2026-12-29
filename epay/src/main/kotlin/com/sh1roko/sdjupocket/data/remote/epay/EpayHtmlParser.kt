package com.sh1roko.sdjupocket.data.remote.epay

import com.sh1roko.sdjupocket.core.common.boundedJsonObject
import com.sh1roko.sdjupocket.data.model.ElectricBill
import com.sh1roko.sdjupocket.data.model.EpayBalance
import com.sh1roko.sdjupocket.data.model.EpayException
import com.sh1roko.sdjupocket.data.model.EpayTransaction
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/** Read-only epay response parsing. Authentication and request limits belong to the host. */
object EpayHtmlParser {
    private val BALANCE_REGEX = Regex("""余额\s*[：:]\s*(\d+(?:\.\d+)?)\s*元""")
    private val ACCOUNT_REGEX = Regex("""账号\s*[：:]\s*(\d+)""")
    private val DATE_REGEX = Regex("""\d{4}\.\d{2}\.\d{2}""")
    private val LINK_REGEX = Regex("""/epay/consume/tradedetail\?billno=(\d+)""")
    private val AMOUNT_REGEX = Regex("""\d+\.\d+""")
    private val ROW_FRAGMENT = Regex("""(?i)^\s*<(?:td|tr|tbody)\b""")
    private val LOGIN_PAGE_MARKERS = listOf("统一身份认证", "lyuapServer", "请输入用户名", "name=\"username\"")
    private val HIDDEN_STYLE = Regex("""(?i)(display\s*:\s*none|visibility\s*:\s*hidden)""")
    private val MAINTENANCE = Regex("维护中|暂停服务|服务暂不可用|系统异常|查询失败")
    private val EMPTY_STATE = Regex(
        """(?:(?:暂无|没有|无|未查询到|没有查询到)(?:任何|相关)?(?:交易记录|消费记录|交易流水|消费流水|流水|记录|交易|数据)|共\s*0\s*条(?:记录)?)[！!。]?""",
    )

    private fun visibleBody(html: String): Element {
        if (html.isBlank() || isSessionChallenge(html)) throw EpayException("校园卡会话已过期")
        // A partial query may return only the table rows. Preserve their cell boundaries.
        val body = Jsoup.parse(if (ROW_FRAGMENT.containsMatchIn(html)) "<table>$html</table>" else html).body()
        body.select("script, style, template, noscript, [hidden], [aria-hidden=true]").remove()
        body.select("[style]").filter { HIDDEN_STYLE.containsMatchIn(it.attr("style")) }.forEach { it.remove() }
        val text = body.text()
        if (body.selectFirst("input[name=username]") != null ||
            (!BALANCE_REGEX.containsMatchIn(text) && LOGIN_PAGE_MARKERS.any { html.contains(it) })
        ) throw EpayException("校园卡会话已过期")
        if (MAINTENANCE.containsMatchIn(text)) throw EpayException("校园卡服务暂不可用，请稍后刷新")
        return body
    }

    fun parseBalance(html: String): EpayBalance {
        val text = visibleBody(html).text()
        val raw = BALANCE_REGEX.findAll(text).map { it.groupValues[1] }.distinct().singleOrNull()
            ?: throw EpayException("未找到唯一的校园卡余额，请稍后刷新")
        val account = ACCOUNT_REGEX.find(text)?.groupValues?.get(1).orEmpty()
        val amount = raw.toDoubleOrNull()?.takeIf { it.isFinite() } ?: throw EpayException("校园卡余额格式无效")
        return EpayBalance(account, amount, raw)
    }

    /** A short page ends backfill permanently. Reject incomplete rows instead of skipping them. */
    fun parseTransactions(html: String): List<EpayTransaction> {
        val body = visibleBody(html)
        val result = ArrayList<EpayTransaction>()
        fun invalidPage(): Nothing = throw EpayException("无法识别校园卡流水，请稍后刷新")
        for (row in body.select("tr")) {
            // Some JSP layouts wrap the statement in a separate layout table.
            if (row.selectFirst("table") != null) continue
            val links = row.select("a[href^=/epay/consume/tradedetail]")
            val date = row.select("div").firstNotNullOfOrNull { DATE_REGEX.matchEntire(it.ownText())?.value }
            val clock = row.selectFirst("div.span_2")
            if (links.isEmpty()) {
                if (date != null || clock != null || row.selectFirst("a.span_1") != null ||
                    row.children().count { it.wholeText().trimStart(' ', '\t', '\n', '\r').startsWith('\u00a0') } >= 2
                ) invalidPage()
                continue
            }
            val link = links.singleOrNull() ?: invalidPage()
            val billNo = LINK_REGEX.matchEntire(link.attr("href"))?.groupValues?.get(1) ?: invalidPage()
            val type = link.text().ifBlank { invalidPage() }
            if (clock == null || date == null) invalidPage()
            val time = EpayTransaction.normalizedTime(date, clock.text())
            // Merchant names can themselves be prices. Read only the dedicated amount cell.
            val merchant = link.closest("td")?.nextElementSibling() ?: invalidPage()
            val cell = merchant.nextElementSibling() ?: invalidPage()
            val value = cell.text().removeSuffix("元").trimEnd()
            if (!AMOUNT_REGEX.matches(value)) invalidPage()
            val amount = value.toDoubleOrNull()?.takeIf { it.isFinite() } ?: invalidPage()
            result.add(
                EpayTransaction(
                    billNo = billNo,
                    date = date,
                    time = time,
                    type = type,
                    peer = merchant.text(),
                    amount = amount,
                    payWay = row.selectFirst("td[width=8%]")?.text().orEmpty(),
                    status = row.selectFirst("span.label")?.text().orEmpty(),
                ),
            )
            if (result.size > 100) invalidPage()
        }
        // Links outside a valid transaction row must not turn a damaged page into a short page.
        if (body.select("a[href^=/epay/consume/tradedetail]").size != result.size) invalidPage()
        if (result.isEmpty() && body.getAllElements().none { EMPTY_STATE.matches(it.ownText().trim()) }) invalidPage()
        return result
    }

    fun parseElectric(json: String): ElectricBill {
        val root = try {
            boundedJsonObject(json, maxDepth = 16)
        } catch (_: IllegalArgumentException) {
            throw EpayException("无法识别电费查询结果，请稍后重试")
        }
        val retCode = root.optString("retcode").trim().toIntOrNull() ?: -1
        if (retCode != 0) {
            val message = root.optString("retmsg")
            if ("会话" in message || "过期" in message || "重新登录" in message) {
                throw EpayException("电费会话已过期")
            }
            throw EpayException("电费查询失败（错误码 $retCode），请核对房间号后重试")
        }
        // retcode=0：房间号格式通过。但接口可能不返回 elecRoomData/restElecDegree
        // 这种情况返回 restDegree=null，由数据源转成「查不到数据」的友好提示。
        val room = root.optJSONArray("elecRoomData")
        val first = if (room != null && room.length() > 0) room.optJSONObject(0) else null
        val degreeText = first?.optString("restElecDegree").orEmpty()
        val degree = degreeText.toDoubleOrNull()?.takeIf { it.isFinite() }
        return ElectricBill(
            roomName = first?.optString("name").orEmpty(),
            meterCode = first?.optString("elecode").orEmpty(),
            restDegree = degree,
            rawJson = json,
        )
    }

    fun isSessionChallenge(html: String): Boolean =
        html.contains("sdp", true) && html.contains("verify", true) &&
            html.contains("session", true) && html.contains("<script", true) &&
            Jsoup.parse(html).body().text().isBlank()
}

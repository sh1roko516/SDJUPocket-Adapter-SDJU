package com.sh1roko.sdjupocket.data.remote.epay

import com.sh1roko.sdjupocket.data.model.EpayException
import org.junit.Assert.*
import org.junit.Test

class EpayHtmlParserTest {
    private val row = """
        <tr><td><div>2028.02.29</div><div class="span_2">093012</div></td>
        <td><a href="/epay/consume/tradedetail?billno=123" class="span_1">消费</a></td>
        <td>&nbsp;1.23</td><td>&nbsp;6.80元</td><td width="8%">&nbsp;校园卡</td>
        <td><span class="label ok">交易成功</span></td></tr>
    """.trimIndent()

    @Test fun onlyVisibleBalanceIsAccepted() {
        val page = """<script>var demo="余额：99元"</script><span hidden>余额：12.30元</span>
            <div>账号：42 余额：<b>0.00</b>元</div>"""
        val balance = EpayHtmlParser.parseBalance(page)
        assertEquals("42", balance.account)
        assertEquals(0.0, balance.balance, 0.0)
        assertEquals("0.00", balance.raw)
        for (bad in listOf("<span hidden>余额：0元</span>", "余额：..元", page + "余额：9元", page + "系统异常")) {
            assertThrows(EpayException::class.java) { EpayHtmlParser.parseBalance(bad) }
        }
    }

    @Test fun merchantIsNotAnAmountAndPostingTimeKeepsSeconds() {
        for ((input, expected) in listOf("3012" to "003012", "93012" to "093012", "193012" to "193012")) {
            val record = EpayHtmlParser.parseTransactions(row.replace("093012", input)).single()
            assertEquals("1.23", record.peer)
            assertEquals(6.80, record.amount, 0.001)
            assertEquals(expected, record.time)
            assertEquals("校园卡", record.payWay)
            assertEquals("交易成功", record.status)
        }
    }

    @Test fun partialPageCannotEndHistory() {
        for (bad in listOf(
            row.replace("6.80元", "6.80?"), row.replace("2028", "2027"),
            row.replace("093012", "236060"), row.replace("billno=123", "billno="),
            row.replace(Regex("<a .*?</a>"), ""), "<div>系统异常</div>",
        )) {
            assertThrows(EpayException::class.java) { EpayHtmlParser.parseTransactions(row + bad) }
        }
        assertEquals(2, EpayHtmlParser.parseTransactions("<table>$row$row</table>").size)
    }

    @Test fun onlyExplicitEmptyStateEndsHistory() {
        assertTrue(EpayHtmlParser.parseTransactions("<td>暂无交易记录</td>").isEmpty())
        for (bad in listOf(
            "<template>暂无交易记录</template>", "<div style='display: none'>暂无数据</div>",
            "<div>暂无数据</div><h2>服务维护中</h2>", "<input name=username><p>暂无数据</p>",
        )) {
            assertThrows(EpayException::class.java) { EpayHtmlParser.parseTransactions(bad) }
        }
    }

    @Test fun electricityRequiresUnambiguousSuccessAndDistinguishesMissingFromZero() {
        val json = """{"retcode":0,"elecRoomData":[{"restElecDegree":"0"}]}"""
        assertEquals(0.0, EpayHtmlParser.parseElectric(json).restDegree!!, 0.0)
        assertNull(EpayHtmlParser.parseElectric("""{"retcode":"0"}""").restDegree)
        for (bad in listOf(
            json.replace(":0", ":0.5"), json.replace(":0", """:1,"retcode":0"""), json + "trailing",
            """{"retcode":1,"retmsg":"private-field"}""",
        )) {
            val error = assertThrows(EpayException::class.java) { EpayHtmlParser.parseElectric(bad) }
            assertFalse(error.message.orEmpty().contains("private-field"))
        }
    }
}

package com.sh1roko.sdjupocket.adapters.sdju.card

import com.sh1roko.sdjupocket.data.model.EpayException
import com.sh1roko.sdjupocket.data.model.EpayTransaction
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SdjuCardSourceTest {
    private val row = EpayTransaction("1", "2028.02.29", "001234", "消费", "餐厅", 8.2, "校园卡", "成功")

    private fun source(amount: Double = 0.0, pages: suspend (Int) -> List<EpayTransaction>) =
        SdjuCardSource(2, { amount }, pages) { LocalDate.of(2028, 3, 1) }

    @Test fun duplicateIdsDoNotShortenThePageOrHideTheNextOne() = runBlocking {
        val payload = source { page ->
            when (page) {
                1 -> listOf(row, row)
                2 -> listOf(row.copy(billNo = "2", type = "微信充值", peer = "", amount = 10.0))
                else -> error("unexpected page")
            }
        }.fetch()
        assertTrue(payload.transactionsUpdated)
        assertEquals("2028-03-01", payload.updatedAt)
        assertEquals(listOf("1", "1", "2"), payload.transactions.map { it.txId })
        assertEquals("2028-02-29 00:12", payload.transactions.first().time)
        assertEquals(8.2, payload.transactions.first().amount, 0.0)
        assertEquals(-10.0, payload.transactions.last().amount, 0.0)
        assertEquals("微信充值", payload.transactions.last().merchant)
    }

    @Test fun shortPageDoesNotFetchAnotherOne() = runBlocking {
        val data = source { page ->
            assertEquals(1, page)
            emptyList()
        }.fetch()
        assertTrue(data.transactionsUpdated)
        assertTrue(data.transactions.isEmpty())
        assertEquals(0.0, data.balance, 0.0)
    }

    @Test fun invalidPageKeepsBalanceButDoesNotPublishPartialHistory() = runBlocking {
        for (invalid in listOf(
            row.copy(time = "250000"), row.copy(date = "2027.02.29"), row.copy(amount = Double.NaN),
            row.copy(billNo = ""), row.copy(type = ""),
            row.copy(status = "交易失败"), row.copy(status = "未付款"), row.copy(status = "未支付"),
        )) {
            val data = source(12.5) { page -> if (page == 1) listOf(row, row) else listOf(invalid) }
            val payload = data.fetch()
            assertFalse(payload.transactionsUpdated)
            assertTrue(payload.transactions.isEmpty())
            assertEquals(12.5, payload.balance, 0.0)
            assertTrue(runCatching { data.fetchPage(2) }.exceptionOrNull() is EpayException)
        }
    }

    @Test fun invalidBalanceAndCancellationAreNotPartialSuccesses() = runBlocking {
        val invalid = source(Double.NaN) { fail("invalid balance"); emptyList() }
        assertTrue(runCatching { invalid.fetch() }.exceptionOrNull() is EpayException)
        val cancelled = source { throw CancellationException() }
        assertTrue(runCatching { cancelled.fetch() }.exceptionOrNull() is CancellationException)
    }
}

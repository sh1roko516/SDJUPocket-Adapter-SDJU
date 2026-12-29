package com.sh1roko.sdjupocket.adapters.sdju.card

import com.sh1roko.sdjupocket.contracts.card.cardToday
import com.sh1roko.sdjupocket.data.model.CardPayload
import com.sh1roko.sdjupocket.data.model.CardTx
import com.sh1roko.sdjupocket.data.model.EpayException
import com.sh1roko.sdjupocket.data.model.EpayTransaction
import com.sh1roko.sdjupocket.data.remote.card.CardDataSource
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class SdjuCardSource(
    override val pageSize: Int,
    private val balance: suspend () -> Double,
    private val transactions: suspend (Int) -> List<EpayTransaction>,
    private val today: () -> LocalDate = ::cardToday,
) : CardDataSource {
    init { require(pageSize > 0) }

    override suspend fun fetch(): CardPayload {
        val context = currentCoroutineContext()
        context.ensureActive()
        val amount = balance()
        context.ensureActive()
        if (!amount.isFinite()) throw EpayException("校园卡余额格式无效")
        val asOf = today()
        // Either recent page may fail. Keep the balance and mark the statement for retry.
        val rows = try {
            val first = fetchPage(1)
            if (first.size < pageSize) first else first + fetchPage(2)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        context.ensureActive()
        return CardPayload(
            balance = amount,
            updatedAt = asOf.toString(),
            transactions = rows.orEmpty(),
            transactionsUpdated = rows != null,
        )
    }

    override suspend fun fetchPage(page: Int): List<CardTx> {
        require(page > 0)
        val context = currentCoroutineContext()
        context.ensureActive()
        val rows = transactions(page)
        context.ensureActive()
        // The host decides whether to fetch another page by its raw size, then deduplicates on insert.
        if (rows.size > pageSize) throw EpayException("校园卡流水条数异常")
        return rows.map { it.toCardTx() }
    }

    private companion object {
        val successStates = setOf("交易成功", "消费成功", "支付成功", "成功", "付款成功", "充值成功", "转账成功", "已付款", "已支付")
    }

    private fun EpayTransaction.toCardTx(): CardTx {
        // The success tab may omit the badge. Do not shorten a full page by filtering rows locally.
        if (status.isNotBlank() && status.trim() !in successStates) {
            throw EpayException("校园卡流水状态异常，请重新查询")
        }
        if (billNo.isBlank() || type.isBlank() || !amount.isFinite() || amount < 0) {
            throw EpayException("校园卡流水字段异常")
        }
        val isoDate = date.replace('.', '-')
        val digits = EpayTransaction.normalizedTime(date, time)
        val hhmm = digits.take(2) + ":" + digits.substring(2, 4)
        val isRecharge = type.contains("充值") || type.contains("转账")
        return CardTx(
            txId = billNo,
            time = isoDate + " " + hhmm,
            merchant = peer.ifBlank { type },
            // 消费记正数、充值记负数
            amount = if (isRecharge) -amount else amount,
            type = if (isRecharge) "充值" else "消费",
        )
    }
}

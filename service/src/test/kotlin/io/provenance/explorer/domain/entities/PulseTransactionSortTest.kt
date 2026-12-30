package io.provenance.explorer.domain.entities

import org.jetbrains.exposed.sql.SortOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class PulseTransactionSortTest {

    private val defaultSort = "order by height desc, tx_id "

    @Test
    fun `sql alias sorts are kept`() {
        assertEquals(
            "order by tx_id ASC ",
            TxCacheRecord.pulseTransactionSortExpr(listOf(SortOrder.ASC), listOf("tx_id"))
        )
        assertEquals(
            "order by denom_total DESC ,price_amount ASC ",
            TxCacheRecord.pulseTransactionSortExpr(
                listOf(SortOrder.DESC, SortOrder.ASC),
                listOf("denom_total", "price_amount")
            )
        )
    }

    @Test
    fun `dto field names map to sql aliases`() {
        assertEquals(
            "order by hash ASC ,height DESC ,tx_timestamp ASC ,denom_total DESC ,price_amount ASC ",
            TxCacheRecord.pulseTransactionSortExpr(
                listOf(SortOrder.ASC, SortOrder.DESC, SortOrder.ASC, SortOrder.DESC, SortOrder.ASC),
                listOf("txHash", "block", "time", "value", "quoteValue")
            )
        )
    }

    @Test
    fun `column names are normalized like postgres identifiers`() {
        assertEquals(
            "order by height DESC ",
            TxCacheRecord.pulseTransactionSortExpr(listOf(SortOrder.DESC), listOf(" HEIGHT "))
        )
    }

    @Test
    fun `injection payloads fall back to the default sort`() {
        val payloads = listOf(
            "(SELECT 1 FROM pg_sleep(2))",
            "tx_id; SELECT pg_sleep(2)",
            "height desc; drop table tx_cache; --",
            "CASE WHEN (1=1) THEN height ELSE 1/0 END",
            "foo123"
        )
        payloads.forEach { payload ->
            val expr = TxCacheRecord.pulseTransactionSortExpr(listOf(SortOrder.ASC), listOf(payload))
            assertEquals(defaultSort, expr, "payload must not reach SQL: $payload")
            assertFalse(expr.contains("pg_sleep"), "payload must not reach SQL: $payload")
        }
    }

    @Test
    fun `one unknown column discards the whole requested sort`() {
        assertEquals(
            defaultSort,
            TxCacheRecord.pulseTransactionSortExpr(
                listOf(SortOrder.ASC, SortOrder.DESC),
                listOf("tx_id", "(SELECT 1 FROM pg_sleep(2))")
            )
        )
    }

    @Test
    fun `empty and mismatched sorts fall back to the default sort`() {
        assertEquals(defaultSort, TxCacheRecord.pulseTransactionSortExpr(emptyList(), emptyList()))
        assertEquals(defaultSort, TxCacheRecord.pulseTransactionSortExpr(listOf(SortOrder.ASC), emptyList()))
        assertEquals(
            defaultSort,
            TxCacheRecord.pulseTransactionSortExpr(listOf(SortOrder.ASC), listOf("tx_id", "height"))
        )
    }
}

package org.elektronnet.mobile.wallet

import java.math.BigDecimal
import org.elektronnet.mobile.ui.model.HistoryModel
import org.elektronnet.mobile.ui.model.RecipientState
import org.elektronnet.mobile.ui.model.SendInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// PQ in the normal send and overview flow: recipient detection, balance split, normal coins without PQ coins
class PqFlowTest {
    private val check = AddressCheck(testnet = false)
    private val uris = PaymentUri("elek", check)
    private val pq = Bech32.encode("be", 2, ByteArray(40) { it.toByte() })
    private val normal = Bech32.encode("be", 0, ByteArray(20) { (it * 7).toByte() })

    private class Fake(val handler: (String) -> Any?) : WalletRpc {
        override fun call(method: String, params: Any, wallet: String?): Any? = handler(method)
    }

    private fun rpc(trusted: String, pqAmounts: List<Pair<Int, Int>>?) = Fake { m ->
        when (m) {
            "getbalances" -> mapOf("mine" to mapOf("trusted" to BigDecimal(trusted), "untrusted_pending" to BigDecimal.ZERO, "immature" to BigDecimal.ZERO, "used" to BigDecimal.ZERO))
            "listpqunspent" -> pqAmounts?.let { list -> mapOf("unspent" to list.map { mapOf("txid" to "aa", "vout" to 0, "address" to pq, "amount" to BigDecimal(it.first), "confirmations" to it.second, "index" to 0) }) }
                ?: throw org.elektronnet.mobile.node.RpcException(-32601, "Method not found")
            else -> null
        }
    }

    @Test
    fun pqRecipientIsUsableAndKeepsItsAddress() {
        val r = SendInput.recipient(" " + pq.uppercase() + " ", uris, check, "elek")
        assertEquals(RecipientState.Pq, r.state)
        assertTrue(r.usable)
        assertEquals(pq, r.address)
        assertEquals(RecipientState.Valid, SendInput.recipient(normal, uris, check, "elek").state)
    }

    @Test
    fun pqAddressInAPaymentLinkIsAccepted() {
        val r = SendInput.recipient("elek:$pq?amount=1", uris, check, "elek")
        assertEquals(RecipientState.Pq, r.state)
        assertEquals(100_000_000L, r.amountLep)
    }

    @Test
    fun onlyConfirmedPqCoinsAreCounted() {
        val reader = WalletReader(rpc("10", listOf(3 to 2, 1 to 0)), "w")
        assertEquals(300_000_000L, reader.pqLep())
    }

    @Test
    fun nodeWithoutPqSupportHasNoPqBalance() {
        assertEquals(0L, WalletReader(rpc("10", null), "w").pqLep())
    }

    @Test
    fun normalSpendableLeavesOutPqCoins() {
        val engine = SendEngine(rpc("10", listOf(4 to 5)), check, "w")
        assertEquals(600_000_000L, engine.spendableLep())
        assertEquals(400_000_000L, engine.pqSpendableLep())
    }

    @Test
    fun overviewSplitsNormalAndPq() {
        val ui = HistoryModel.balance(Balances(1_000_000_000L, 0, 0), synced = true, hasHistory = true, pqLep = 400_000_000L)
        assertEquals(1_000_000_000L, ui.trustedLep)
        assertEquals(400_000_000L, ui.pqLep)
        assertEquals(0L, HistoryModel.balance(Balances(5, 0, 0), synced = true, hasHistory = true).pqLep)
        assertEquals(5L, HistoryModel.balance(Balances(5, 0, 0), synced = true, hasHistory = true, pqLep = 99L).pqLep)
        assertNull(HistoryModel.balance(null, synced = true, hasHistory = false).amountText)
    }
}

package org.elektronnet.mobile.wallet

import java.math.BigDecimal
import org.elektronnet.mobile.node.RpcException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PqWalletTest {
    private val check = AddressCheck(testnet = true, hrp = "rbe")
    private val program = ByteArray(40) { it.toByte() }
    private val pqAddress = Bech32.encode("rbe", 2, program)
    private val nativeAddress = "rbe1qw508d6qejxtdg4y5r3zarvary0c5xw7kfeae7y"

    private class Fake(val handler: (String, Any) -> Any?) : WalletRpc {
        val calls = mutableListOf<Pair<String, Any>>()
        override fun call(method: String, params: Any, wallet: String?): Any? {
            calls += method to params
            return handler(method, params)
        }
    }

    private fun wallet(rpc: WalletRpc) = PqWallet(rpc, check, "w")

    @Test
    fun recognizesPqAddressesOnly() {
        val w = wallet(Fake { _, _ -> null })
        assertTrue(w.isPqAddress(pqAddress))
        assertTrue(w.isPqAddress(pqAddress.uppercase()))
        assertFalse(w.isPqAddress(nativeAddress))
        assertFalse(w.isPqAddress(Bech32.encode("rbe", 2, ByteArray(32))))
        assertFalse(w.isPqAddress("garbage"))
    }

    @Test
    fun readsBalanceAndStandbyFlag() {
        val rpc = Fake { m, _ ->
            assertEquals("listpqunspent", m)
            mapOf(
                "balance" to 3.5, "standby" to true,
                "unspent" to listOf(
                    mapOf("txid" to "aa", "vout" to 1, "address" to pqAddress, "amount" to BigDecimal("1.25"), "confirmations" to 3, "index" to 0),
                    mapOf("txid" to "bb", "vout" to 0, "address" to pqAddress, "amount" to BigDecimal("2.25"), "confirmations" to 1, "index" to 1),
                ),
            )
        }
        val b = wallet(rpc).balance()
        assertEquals(350_000_000L, b.totalLep)
        assertEquals(2, b.coins.size)
        assertTrue(b.standby)
    }

    @Test
    fun sendUnlocksPaysAndLocksAgain() {
        val rpc = Fake { m, _ ->
            when (m) {
                "sendpq" -> mapOf("txid" to "ab".repeat(32), "fee" to BigDecimal("0.00012"), "suite" to "ML-DSA-44")
                "getwalletinfo" -> mapOf("unlocked_until" to 0)
                "gettransaction" -> mapOf("hex" to "0200")
                else -> null
            }
        }
        val sent = wallet(rpc).send(pqAddress, 150_000_000L, BigDecimal("2.5"), false, "pw")
        assertEquals("ML-DSA-44", sent.suite)
        assertEquals(12_000L, sent.feeLep)
        val names = rpc.calls.map { it.first }
        assertEquals("walletpassphrase", names.first())
        assertTrue("walletlock" in names)
        assertTrue("sendrawtransaction" in names)
        val params = rpc.calls.first { it.first == "sendpq" }.second as List<*>
        assertEquals(pqAddress, params[0])
        assertEquals(0, BigDecimal("1.5").compareTo(params[1] as BigDecimal))
    }

    @Test
    fun wrongPassphraseAndRefusals() {
        fun failure(handler: (String, Any) -> Any?, block: (PqWallet) -> Unit): PqFailure {
            try {
                block(wallet(Fake(handler)))
            } catch (e: PqException) {
                return e.failure
            }
            fail("expected PqException")
            return PqFailure.Unknown
        }
        assertEquals(PqFailure.WrongPassphrase, failure({ _, _ -> throw RpcException(-14, "bad") }) { it.send(pqAddress, 1000, null, false, "x") })
        assertEquals(PqFailure.NotActive, failure({ m, _ -> if (m == "sendpq") throw RpcException(-4, "PQ outputs are not active yet") else null }) { it.send(pqAddress, 1000, null, false, "") })
        assertEquals(PqFailure.InsufficientFunds, failure({ m, _ -> if (m == "sendpq") throw RpcException(-4, "Insufficient PQ funds") else null }) { it.send(pqAddress, 1000, null, false, "") })
        assertEquals(PqFailure.InvalidAmount, failure({ _, _ -> null }) { it.send(pqAddress, 0, null, false, "") })
        assertEquals(PqFailure.InvalidAddress, failure({ _, _ -> null }) { it.send("nonsense", 1000, null, false, "") })
        assertEquals(PqFailure.ForeignNetwork, failure({ _, _ -> null }) { it.send(Bech32.encode("bc", 2, program), 1000, null, false, "") })
        assertEquals(PqFailure.NoSeed, failure({ _, _ -> null }) { it.importSeed("zz", "") })
    }

    @Test
    fun seedImportRescans() {
        val rpc = Fake { _, _ -> null }
        wallet(rpc).importSeed("ab".repeat(32), "")
        assertEquals(listOf("importpqseed", "rescanblockchain"), rpc.calls.map { it.first })
    }
}

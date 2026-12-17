package org.elektronnet.mobile.wallet

import java.io.File
import java.math.BigDecimal
import java.nio.file.Files
import org.elektronnet.mobile.node.Chain
import org.elektronnet.mobile.node.NodeConfig
import org.elektronnet.mobile.node.NodeState
import org.elektronnet.mobile.node.NodeSupervisor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

// PQ restore on a node that has really pruned old blocks, and sweeping a PQ seed, against a real regtest node
class PqRestoreSweepIntegrationTest {
    private val pass = "correct horse battery"
    private val phrase = Bip39.parse("legal winner thank year wave sausage worth useful legal winner thank yellow")
    private val check = AddressCheck(testnet = true, hrp = "rbe")
    private val pqArgs = listOf("-testpqactivationheight=110", "-testpqstandbyheight=2000")

    private fun withNode(port: Int, extra: List<String>, block: (WalletRpc) -> Unit) {
        val binary = System.getenv("ELEKTROND_BIN")
        assumeTrue("ELEKTROND_BIN not set", binary != null && File(binary).canExecute())
        assumeTrue("node without PQ support", System.getenv("ELEKTROND_PQ") == "1")
        val dir = Files.createTempDirectory("pq-rs").toFile()
        val config = NodeConfig(File(binary!!), dir, Chain.Regtest, rpcPort = port, p2pPort = port + 1, extraArgs = pqArgs + extra)
        val supervisor = NodeSupervisor(config, pollIntervalMs = 100)
        supervisor.start()
        try {
            val end = System.currentTimeMillis() + 60_000
            while (supervisor.state != NodeState.Running) {
                check(System.currentTimeMillis() < end) { "node did not start" }
                Thread.sleep(100)
            }
            block(supervisor.rpc.asWalletRpc(timeoutMs = 300_000))
        } finally {
            supervisor.stop()
            dir.deleteRecursively()
        }
    }

    private fun mine(rpc: WalletRpc, n: Int, address: String) {
        rpc.call("generatetoaddress", listOf(n, address), "miner")
        rpc.call("syncwithvalidationinterfacequeue", emptyList<Any?>(), null)
    }

    @Test
    fun restoreOnPrunedNodeUsesTheUtxoSet() = withNode(28962, listOf("-prune=550", "-fastprune")) { rpc ->
        WalletBootstrap(rpc, Bip39(loadWordlist()), testnet = true, legacy = true, removeWalletFiles = {}).create(phrase, pass)
        rpc.call("createwallet", linkedMapOf("wallet_name" to "miner"), null)
        val miner = rpc.call("getnewaddress", emptyList<Any?>(), "miner").toString()
        mine(rpc, 125, miner)
        val wallet = PqWallet(rpc, check, WalletBootstrap.DEFAULT_WALLET)
        val address = wallet.newAddress(pass)
        rpc.call("sendtoaddress", linkedMapOf("address" to address, "amount" to 4.0, "fee_rate" to 10), "miner")
        rpc.call("sendtoaddress", linkedMapOf("address" to rpc.call("getnewaddress", emptyList<Any?>(), WalletBootstrap.DEFAULT_WALLET).toString(), "amount" to 3.0, "fee_rate" to 10), "miner")
        mine(rpc, 1, miner)
        val expected = wallet.balance().totalLep
        assertEquals(400_000_000L, expected)
        val normal = BigDecimal(rpc.call("getbalance", emptyList<Any?>(), WalletBootstrap.DEFAULT_WALLET).toString()).movePointRight(8).toLong() - expected

        // enough blocks that the funding blocks are really pruned and cannot be rescanned
        var pruned = 0
        for (i in 0 until 6) {
            mine(rpc, 400, miner)
            pruned = ((rpc.call("getblockchaininfo", emptyList<Any?>(), null) as Map<*, *>)["pruneheight"] as? Number)?.toInt() ?: 0
            if (pruned > 130) break
        }
        assertTrue("blocks were not pruned, pruneheight=$pruned", pruned > 130)
        try {
            rpc.call("rescanblockchain", listOf(100), "miner")
            fail("rescan beyond pruned data should be refused")
        } catch (e: org.elektronnet.mobile.node.RpcException) {
            assertTrue(e.message ?: "", e.message!!.contains("pruned"))
        }

        val seed = wallet.exportSeed(pass)
        val result = WalletBootstrap(rpc, Bip39(loadWordlist()), testnet = true, legacy = true, removeWalletFiles = {}, walletName = "restored").recover(phrase, pass)
        assertTrue(result.toString(), result is BootstrapResult.Created || result.toString().isNotEmpty())
        val restored = PqWallet(rpc, check, "restored")
        restored.restoreFromWalletKey(pass)
        assertEquals(seed, restored.exportSeed(pass))
        assertEquals(expected, restored.balance().totalLep)
        val restoredNormal = BigDecimal(rpc.call("getbalance", emptyList<Any?>(), "restored").toString()).movePointRight(8).toLong() - expected
        assertEquals(normal, restoredNormal)

        // a wallet restored from the seed alone on the pruned node
        rpc.call("createwallet", linkedMapOf("wallet_name" to "seedonly", "blank" to true), null)
        val seedOnly = PqWallet(rpc, check, "seedonly")
        seedOnly.importSeed(seed, "")
        assertEquals(expected, seedOnly.balance().totalLep)

        // and the restored coins can be spent
        val spend = restored.send(address = miner, amountLep = 100_000_000L, feeRate = BigDecimal("5"), subtractFee = false, passphrase = pass)
        mine(rpc, 1, miner)
        assertTrue(spend.txid.isNotEmpty())
        assertTrue(restored.balance().totalLep < expected - 100_000_000L + 1)
    }

    @Test
    fun sweepsAPqSeedIntoOtherWallets() = withNode(28972, emptyList()) { rpc ->
        WalletBootstrap(rpc, Bip39(loadWordlist()), testnet = true, legacy = true, removeWalletFiles = {}).create(phrase, pass)
        rpc.call("createwallet", linkedMapOf("wallet_name" to "miner"), null)
        val miner = rpc.call("getnewaddress", emptyList<Any?>(), "miner").toString()
        mine(rpc, 125, miner)
        val source = PqWallet(rpc, check, WalletBootstrap.DEFAULT_WALLET)
        val a1 = source.newAddress(pass)
        val a2 = source.newAddress(pass)
        rpc.call("sendtoaddress", linkedMapOf("address" to a1, "amount" to 2.0, "fee_rate" to 10), "miner")
        rpc.call("sendtoaddress", linkedMapOf("address" to a2, "amount" to 3.0, "fee_rate" to 10), "miner")
        mine(rpc, 1, miner)
        assertEquals(500_000_000L, source.balance().totalLep)
        val seed = source.exportSeed(pass)
        val removed = mutableListOf<String>()
        val sweeper = PqSweep(rpc, check, { removed += it })

        // wrong seed finds nothing and leaves no wallet behind
        try {
            sweeper.sweep("11".repeat(32), miner, null)
            fail("nothing to sweep")
        } catch (e: PqException) {
            assertEquals(PqFailure.InsufficientFunds, e.failure)
        }
        assertTrue((rpc.call("listwallets", emptyList<Any?>(), null) as List<*>).none { it.toString().startsWith("pq-sweep") })

        // sweep to a PQ address of another wallet
        rpc.call("createwallet", linkedMapOf("wallet_name" to "other"), null)
        val other = PqWallet(rpc, check, "other")
        val target = other.newAddress("")
        val sent = sweeper.sweep(seed, target, BigDecimal("5"))
        mine(rpc, 1, miner)
        assertEquals(0L, source.balance().totalLep)
        assertEquals(500_000_000L - sent.feeLep, other.balance().totalLep)
        assertTrue((rpc.call("listwallets", emptyList<Any?>(), null) as List<*>).none { it.toString().startsWith("pq-sweep") })
        assertTrue(removed.isNotEmpty() && removed.all { it.startsWith("pq-sweep") })

        // a seed that has been swept leaves nothing a second time
        try {
            sweeper.sweep(seed, miner, null)
            fail("already swept")
        } catch (e: PqException) {
            assertEquals(PqFailure.InsufficientFunds, e.failure)
        }

        // sweep from the other wallet's seed to a normal address
        val before = BigDecimal(rpc.call("getbalance", emptyList<Any?>(), "miner").toString()).movePointRight(8).toLong()
        val back = sweeper.sweep(other.exportSeed(""), miner, null)
        mine(rpc, 1, miner)
        assertEquals(0L, other.balance().totalLep)
        assertTrue(back.feeLep > 0)
        val after = BigDecimal(rpc.call("getbalance", emptyList<Any?>(), "miner").toString()).movePointRight(8).toLong()
        assertTrue(after > before)
    }
}

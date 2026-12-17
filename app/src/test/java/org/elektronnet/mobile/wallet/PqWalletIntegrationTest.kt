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
import org.junit.Assume.assumeTrue
import org.junit.Test

// Runs the PQ wallet against a real regtest node that has PQ activation and the standby switch enabled
class PqWalletIntegrationTest {
    private val pass = "correct horse battery"
    private val phrase = Bip39.parse("legal winner thank year wave sausage worth useful legal winner thank yellow")
    private val check = AddressCheck(testnet = true, hrp = "rbe")

    private fun withNode(port: Int, block: (WalletRpc) -> Unit) {
        val binary = System.getenv("ELEKTROND_BIN")
        assumeTrue("ELEKTROND_BIN not set", binary != null && File(binary).canExecute())
        assumeTrue("node without PQ support", System.getenv("ELEKTROND_PQ") == "1")
        val dir = Files.createTempDirectory("pq-it").toFile()
        val config = NodeConfig(File(binary!!), dir, Chain.Regtest, rpcPort = port, p2pPort = port + 1, extraArgs = listOf("-testpqactivationheight=110", "-testpqstandbyheight=140"))
        val supervisor = NodeSupervisor(config, pollIntervalMs = 100)
        supervisor.start()
        try {
            val end = System.currentTimeMillis() + 60_000
            while (supervisor.state != NodeState.Running) {
                check(System.currentTimeMillis() < end) { "node did not start" }
                Thread.sleep(100)
            }
            block(supervisor.rpc.asWalletRpc(timeoutMs = 120_000))
        } finally {
            supervisor.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun receivesSendsAndSwitchesSuite() = withNode(28952) { rpc ->
        WalletBootstrap(rpc, Bip39(loadWordlist()), testnet = true, legacy = true, removeWalletFiles = {}).create(phrase, pass)
        rpc.call("createwallet", linkedMapOf("wallet_name" to "miner"), null)
        val miner = rpc.call("getnewaddress", emptyList<Any?>(), "miner").toString()
        rpc.call("generatetoaddress", listOf(125, miner), "miner")
        rpc.call("syncwithvalidationinterfacequeue", emptyList<Any?>(), null)
        val wallet = PqWallet(rpc, check, WalletBootstrap.DEFAULT_WALLET)

        val address = wallet.newAddress(pass)
        assertTrue(wallet.isPqAddress(address))
        assertTrue(address.startsWith("rbe1z"))

        rpc.call("sendtoaddress", linkedMapOf("address" to address, "amount" to 4.0, "fee_rate" to 10), "miner")
        rpc.call("generatetoaddress", listOf(1, miner), "miner")
        rpc.call("syncwithvalidationinterfacequeue", emptyList<Any?>(), null)
        val funded = wallet.balance()
        assertEquals(400_000_000L, funded.totalLep)
        assertEquals(false, funded.standby)

        val primary = wallet.send(address = miner, amountLep = 100_000_000L, feeRate = BigDecimal("5"), subtractFee = false, passphrase = pass)
        assertEquals("ML-DSA-44", primary.suite)
        rpc.call("generatetoaddress", listOf(1, miner), "miner")
        rpc.call("syncwithvalidationinterfacequeue", emptyList<Any?>(), null)
        assertTrue(wallet.balance().totalLep in 299_000_000L..300_000_000L)

        // the normal balance still works and ignores the PQ coins
        val receive = ReceiveWallet(rpc, object : AddressStore { override var current: String? = null })
        assertTrue(!wallet.isPqAddress(receive.newAddress()))

        rpc.call("generatetoaddress", listOf(140 - 127 - 1 + 1, miner), "miner")

        rpc.call("syncwithvalidationinterfacequeue", emptyList<Any?>(), null)
        assertEquals(true, wallet.balance().standby)
        val standby = wallet.send(address = miner, amountLep = 50_000_000L, feeRate = null, subtractFee = false, passphrase = pass)
        assertEquals("SLH-DSA-SHA2-128s", standby.suite)
        rpc.call("generatetoaddress", listOf(1, miner), "miner")
        rpc.call("syncwithvalidationinterfacequeue", emptyList<Any?>(), null)

        val seed = wallet.exportSeed(pass)
        assertEquals(64, seed.length)

        // the same recovery phrase in a new wallet finds the PQ coins again, without a separate PQ backup
        val before = wallet.balance().totalLep
        WalletBootstrap(rpc, Bip39(loadWordlist()), testnet = true, legacy = true, removeWalletFiles = {}, walletName = "restored").create(phrase, pass)
        val restored = PqWallet(rpc, check, "restored")
        restored.restoreFromWalletKey(pass)
        assertEquals(seed, restored.exportSeed(pass))
        assertEquals(before, restored.balance().totalLep)

        // the restored wallet spends the recovered coins
        val spend = restored.send(address = miner, amountLep = 100_000_000L, feeRate = BigDecimal("5"), subtractFee = false, passphrase = pass)
        rpc.call("generatetoaddress", listOf(1, miner), "miner")
        rpc.call("syncwithvalidationinterfacequeue", emptyList<Any?>(), null)
        assertTrue(restored.balance().totalLep < before - 100_000_000L + 1)
        assertTrue(spend.txid.isNotEmpty())
    }
}

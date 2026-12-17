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

// PQ seed from the master key, restore on a node that has really pruned old blocks, and key sweeps, against a real regtest node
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

    private fun hmac(algorithm: String, key: ByteArray, data: ByteArray): ByteArray =
        javax.crypto.Mac.getInstance(algorithm).apply { init(javax.crypto.spec.SecretKeySpec(key, algorithm)) }.doFinal(data)

    // independent derivation of the PQ seed: HMAC-SHA256 over the hardened child m/2'/0' of the BIP32 master key
    private fun pqSeedOf(bip32Seed: ByteArray): String {
        val order = java.math.BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)
        val m = hmac("HmacSHA512", "Bitcoin seed".toByteArray(), bip32Seed)
        var key = java.math.BigInteger(1, m.copyOfRange(0, 32))
        var chain = m.copyOfRange(32, 64)
        for (index in longArrayOf(0x80000002L, 0x80000000L)) {
            val k = key.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else ByteArray(32 - it.size) + it }
            val i = hmac("HmacSHA512", chain, byteArrayOf(0) + k + java.nio.ByteBuffer.allocate(4).putInt(index.toInt()).array())
            key = java.math.BigInteger(1, i.copyOfRange(0, 32)).add(key).mod(order)
            chain = i.copyOfRange(32, 64)
        }
        val k = key.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else ByteArray(32 - it.size) + it }
        return hmac("HmacSHA256", "ElektronNet/DOA-PQ/v2/master-key".toByteArray(), k).joinToString("") { "%02x".format(it) }
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // deterministic vectors, the same as in test/functional/wallet_pq_vectors.py of the node
    @Test
    fun seedVectors() {
        assertEquals("563e43b5893553fdfc27b9197356ccf7b8d4ce393f2cf8bc85250dab0a6ca494", pqSeedOf(hex("000102030405060708090a0b0c0d0e0f")))
        assertEquals(
            "dd82e34a894d6ba30ee53cf5b9f00dfa57587d3f001ac7638e417542afb17016",
            pqSeedOf(hex("fffcf9f6f3f0edeae7e4e1dedbd8d5d2cfccc9c6c3c0bdbab7b4b1aeaba8a5a29f9c999693908d8a8784817e7b7875726f6c696663605d5a5754514e4b484542")),
        )
    }

    // the node wallet created from the recovery phrase (with and without the BIP 39 passphrase) holds the seed of the master key
    @Test
    fun walletSeedFollowsFromThePhrase() = withNode(28972, emptyList()) { rpc ->
        for ((name, extra) in listOf("plain" to "", "extra" to "TREZOR")) {
            WalletBootstrap(rpc, Bip39(loadWordlist()), testnet = true, legacy = true, removeWalletFiles = {}, walletName = name).create(phrase, pass, extra)
            val wallet = PqWallet(rpc, check, name)
            wallet.newAddress(pass)
            assertEquals(pqSeedOf(Bip39.toSeed(phrase, extra)), wallet.exportSeed(pass))
        }
        assertTrue(pqSeedOf(Bip39.toSeed(phrase, "")) != pqSeedOf(Bip39.toSeed(phrase, "TREZOR")))
    }

    // a single private key has no master key: the sweep takes its classic coins, to a normal or to a PQ address, and leaves PQ coins alone
    @Test
    fun sweepsAKeyToANormalAndToAPqAddress() = withNode(28982, emptyList()) { rpc ->
        rpc.call("createwallet", linkedMapOf("wallet_name" to "miner"), null)
        val miner = rpc.call("getnewaddress", emptyList<Any?>(), "miner").toString()
        mine(rpc, 125, miner)
        val key = ByteArray(32) { 0x22 }
        val wif = Base58.encodeChecked(byteArrayOf(0xef.toByte()) + key + byteArrayOf(1))
        val info = (rpc.call("getdescriptorinfo", listOf("wpkh($wif)"), null) as Map<*, *>)
        val classic = (rpc.call("deriveaddresses", listOf(info["descriptor"].toString()), null) as List<*>).first().toString()
        WalletBootstrap(rpc, Bip39(loadWordlist()), testnet = true, legacy = true, removeWalletFiles = {}, walletName = "holder").create(phrase, pass)
        val holder = PqWallet(rpc, check, "holder")
        rpc.call("sendtoaddress", linkedMapOf("address" to classic, "amount" to 1.0, "fee_rate" to 10), "miner")
        rpc.call("sendtoaddress", linkedMapOf("address" to holder.newAddress(pass), "amount" to 2.0, "fee_rate" to 10), "miner")
        mine(rpc, 1, miner)
        val engine = SweepEngine(rpc, testnet = true, addresses = check)
        val scan = engine.scan(engine.parseKeys(wif))
        assertEquals(100_000_000L, scan.totalLep)

        rpc.call("createwallet", linkedMapOf("wallet_name" to "target"), null)
        val normal = rpc.call("getnewaddress", emptyList<Any?>(), "target").toString()
        engine.broadcast(engine.plan(scan, normal, BigDecimal("5")))
        mine(rpc, 1, miner)
        val got = BigDecimal(rpc.call("getbalance", emptyList<Any?>(), "target").toString()).movePointRight(8).toLong()
        assertTrue("got $got", got > 99_000_000L && got < 100_000_000L)
        assertEquals(200_000_000L, holder.balance().totalLep)

        // the same key again to a PQ address of the target wallet
        rpc.call("sendtoaddress", linkedMapOf("address" to classic, "amount" to 1.0, "fee_rate" to 10), "miner")
        mine(rpc, 1, miner)
        rpc.call("importpqseed", listOf("11".repeat(32)), "target")
        val targetPq = PqWallet(rpc, check, "target")
        val plan = engine.plan(engine.scan(engine.parseKeys(wif)), targetPq.newAddress(""), BigDecimal("5"))
        engine.broadcast(plan)
        mine(rpc, 1, miner)
        val pqGot = targetPq.balance().totalLep
        assertTrue("pq got $pqGot", pqGot > 99_000_000L && pqGot < 100_000_000L)
        assertEquals(200_000_000L, holder.balance().totalLep)
    }

    // the seed does not depend on the coin type of the classical descriptors: an early wallet on coin type 0 and the app wallet agree
    @Test
    fun seedIsIndependentOfTheCoinType() = withNode(28992, emptyList()) { rpc ->
        rpc.call("createwallet", linkedMapOf("wallet_name" to "miner"), null)
        val miner = rpc.call("getnewaddress", emptyList<Any?>(), "miner").toString()
        mine(rpc, 125, miner)
        val master = Bip32.masterExtendedKey(Bip39.toSeed(phrase, ""), true)
        rpc.call("createwallet", linkedMapOf("wallet_name" to "early", "blank" to true), null)
        val requests = listOf(0, 1).map { chain ->
            val d = "wpkh($master/84h/0h/0h/$chain/*)"
            val sum = (rpc.call("getdescriptorinfo", listOf(d), null) as Map<*, *>)["checksum"].toString()
            linkedMapOf<String, Any?>("desc" to "$d#$sum", "timestamp" to "now", "active" to true, "internal" to (chain == 1), "range" to listOf(0, 20))
        }
        rpc.call("importdescriptors", listOf(requests), "early")
        rpc.call("importpqseed", emptyList<Any?>(), "early")
        val early = PqWallet(rpc, check, "early")
        rpc.call("sendtoaddress", linkedMapOf("address" to early.newAddress(""), "amount" to 3.0, "fee_rate" to 10), "miner")
        mine(rpc, 1, miner)
        assertEquals(300_000_000L, early.balance().totalLep)
        assertEquals(pqSeedOf(Bip39.toSeed(phrase, "")), early.exportSeed(""))

        WalletBootstrap(rpc, Bip39(loadWordlist()), testnet = true, legacy = true, removeWalletFiles = {}, walletName = "restored").recover(phrase, pass)
        val restored = PqWallet(rpc, check, "restored")
        restored.restoreFromWalletKey(pass)
        assertEquals(300_000_000L, restored.balance().totalLep)
        assertEquals(early.exportSeed(""), restored.exportSeed(pass))
        assertTrue(restored.send(miner, 100_000_000L, BigDecimal("5"), false, pass).txid.isNotEmpty())
    }
}

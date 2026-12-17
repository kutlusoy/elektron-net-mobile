package org.elektronnet.mobile.wallet

import java.math.BigDecimal
import org.elektronnet.mobile.node.RpcException

enum class PqFailure { NotActive, InvalidAddress, ForeignNetwork, InvalidAmount, InsufficientFunds, WrongPassphrase, NodeNotReady, NoSeed, Rejected, Unknown }

class PqException(val failure: PqFailure, detail: String = "") : Exception(detail)

data class PqCoin(val txid: String, val vout: Int, val address: String, val amountLep: Long, val confirmations: Int)

data class PqBalance(val totalLep: Long, val coins: List<PqCoin>, val standby: Boolean)

data class PqSent(val txid: String, val feeLep: Long, val suite: String)

// Post-quantum outputs of the node wallet (EIP-2). The default receive address stays the cheap native one, PQ is opt-in.
class PqWallet(
    private val rpc: WalletRpc,
    private val addresses: AddressCheck,
    private val walletName: String = WalletBootstrap.DEFAULT_WALLET,
    removeWalletFiles: (String) -> Unit = {},
) {
    private val sweep = PqSweep(rpc, addresses, removeWalletFiles)

    fun isPqAddress(raw: String): Boolean = addresses.classify(raw) == AddressKind.PostQuantum

    fun balance(): PqBalance {
        val result = guard { rpc.call("listpqunspent", emptyList<Any?>(), walletName) as Map<*, *> }
        val coins = (result["unspent"] as? List<*>).orEmpty().map {
            val o = it as Map<*, *>
            PqCoin(o["txid"].toString(), (o["vout"] as Number).toInt(), o["address"].toString(), lep(o["amount"]), (o["confirmations"] as Number).toInt())
        }
        return PqBalance(coins.sumOf { it.amountLep }, coins, result["standby"] == true)
    }

    fun newAddress(passphrase: String): String = unlocked(passphrase) {
        guard { rpc.call("getnewpqaddress", emptyList<Any?>(), walletName).toString() }
    }

    fun send(address: String, amountLep: Long, feeRate: BigDecimal?, subtractFee: Boolean, passphrase: String): PqSent {
        if (amountLep <= 0) throw PqException(PqFailure.InvalidAmount)
        when (addresses.classify(address)) {
            AddressKind.Native, AddressKind.PostQuantum -> Unit
            is AddressKind.ForeignNetwork -> throw PqException(PqFailure.ForeignNetwork)
            else -> throw PqException(PqFailure.InvalidAddress)
        }
        val params = mutableListOf<Any?>(addresses.normalized(address), BigDecimal(amountLep).movePointLeft(8), feeRate, subtractFee)
        return unlocked(passphrase) {
            val r = guard { rpc.call("sendpq", params, walletName) as Map<*, *> }
            val txid = r["txid"].toString()
            relay(txid)
            PqSent(txid, lep(r["fee"]), r["suite"].toString())
        }
    }

    fun exportSeed(passphrase: String): String = unlocked(passphrase) { guard { rpc.call("dumppqseed", emptyList<Any?>(), walletName).toString() } }

    fun importSeed(seedHex: String, passphrase: String) {
        if (!Regex("^[0-9a-fA-F]{64}$").matches(seedHex.trim())) throw PqException(PqFailure.NoSeed)
        unlocked(passphrase) {
            guard { rpc.call("importpqseed", listOf(seedHex.trim()), walletName) }
            rescan()
        }
    }

    // the PQ seed follows from the wallet key: after a restore from the mnemonic or private key this finds the PQ coins again.
    // Coin type 1370 is the default, early wallets used coin type 0, so the seed of the first receive chain that holds PQ coins is taken
    fun restoreFromWalletKey(passphrase: String) {
        unlocked(passphrase) {
            val seeds = runCatching {
                (rpc.call("listpqseeds", emptyList<Any?>(), walletName) as List<*>).map { (it as Map<*, *>)["seed"].toString() }
            }.getOrDefault(emptyList())
            val chosen = seeds.firstOrNull { runCatching { sweep.peek(it) }.getOrDefault(0L) > 0 } ?: seeds.firstOrNull()
            try {
                rpc.call("importpqseed", if (chosen == null) emptyList<Any?>() else listOf(chosen), walletName)
            } catch (e: RpcException) {
                if (e.message?.contains("already has a PQ seed") != true) throw PqException(map(e), e.message ?: "")
            }
            rescan()
        }
    }

    // a pruned node cannot rescan old blocks: importpqseed has then already credited the coins from the UTXO set
    internal fun rescanAfterImport() = rescan()

    private fun rescan() {
        try {
            guard { rpc.call("rescanblockchain", emptyList<Any?>(), walletName) }
        } catch (e: PqException) {
            if (e.message?.contains("pruned", ignoreCase = true) != true) throw e
        }
    }

    // a blocks-only node does not broadcast wallet transactions, so the transaction is submitted explicitly, an already known one is fine
    private fun relay(txid: String) {
        val hex = (runCatching { rpc.call("gettransaction", listOf(txid), walletName) as? Map<*, *> }.getOrNull())?.get("hex")?.toString() ?: return
        try {
            rpc.call("sendrawtransaction", listOf(hex), null)
        } catch (e: RpcException) {
            if (e.code != ALREADY_KNOWN) throw PqException(PqFailure.Rejected, e.message ?: "")
        }
    }

    private fun <T> unlocked(passphrase: String, block: () -> T): T {
        var unlocked = false
        try {
            if (passphrase.isNotEmpty()) {
                try {
                    rpc.call("walletpassphrase", listOf(passphrase, UNLOCK_SECONDS), walletName)
                    unlocked = true
                } catch (e: RpcException) {
                    throw PqException(if (e.code == WRONG_PASSPHRASE) PqFailure.WrongPassphrase else map(e), e.message ?: "")
                }
            }
            return block()
        } finally {
            if (unlocked) WalletLock.lock(rpc, walletName, passphrase)
        }
    }

    private fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: RpcException) {
        throw PqException(map(e), e.message ?: "")
    }

    private fun map(e: RpcException): PqFailure = when {
        e.inWarmup -> PqFailure.NodeNotReady
        e.message?.contains("not active yet") == true -> PqFailure.NotActive
        e.message?.contains("Insufficient PQ funds") == true -> PqFailure.InsufficientFunds
        e.message?.contains("no PQ seed") == true -> PqFailure.NoSeed
        e.code == WALLET_UNLOCK_NEEDED -> PqFailure.WrongPassphrase
        else -> PqFailure.Rejected
    }

    private fun lep(value: Any?): Long = BigDecimal(value.toString()).movePointRight(8).setScale(0, java.math.RoundingMode.HALF_UP).toLong()

    private companion object {
        const val UNLOCK_SECONDS = 120
        const val WRONG_PASSPHRASE = -14
        const val WALLET_UNLOCK_NEEDED = -13
        const val ALREADY_KNOWN = -27
    }
}

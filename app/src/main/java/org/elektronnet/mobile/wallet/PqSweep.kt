package org.elektronnet.mobile.wallet

import java.math.BigDecimal
import org.elektronnet.mobile.node.RpcException

// Moves every PQ output of a PQ seed into one destination. The seed is loaded into a throwaway wallet that is removed afterwards.
class PqSweep(
    private val rpc: WalletRpc,
    private val addresses: AddressCheck,
    private val removeWalletFiles: (String) -> Unit,
    private val prefix: String = "pq-sweep",
) {
    fun sweep(seedHex: String, destination: String, feeRate: BigDecimal?): PqSent {
        val seed = seedHex.trim()
        if (!Regex("^[0-9a-fA-F]{64}$").matches(seed)) throw PqException(PqFailure.NoSeed)
        when (addresses.classify(destination)) {
            AddressKind.Native, AddressKind.PostQuantum -> Unit
            is AddressKind.ForeignNetwork -> throw PqException(PqFailure.ForeignNetwork)
            else -> throw PqException(PqFailure.InvalidAddress)
        }
        val walletName = prefix + "-" + System.currentTimeMillis()
        var created = false
        try {
            guard { rpc.call("createwallet", linkedMapOf("wallet_name" to walletName, "blank" to true, "descriptors" to true), null) }
            created = true
            guard { rpc.call("importpqseed", listOf(seed), walletName) }
            val pq = PqWallet(rpc, addresses, walletName)
            pq.rescanAfterImport()
            val total = pq.balance().coins.filter { it.confirmations > 0 }.sumOf { it.amountLep }
            if (total <= 0) throw PqException(PqFailure.InsufficientFunds)
            return pq.send(destination, total, feeRate, subtractFee = true, passphrase = "")
        } finally {
            if (created) {
                runCatching { rpc.call("unloadwallet", listOf(walletName), null) }
                runCatching { removeWalletFiles(walletName) }
            }
        }
    }

    private fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: RpcException) {
        throw PqException(if (e.inWarmup) PqFailure.NodeNotReady else PqFailure.Rejected, e.message ?: "")
    }
}

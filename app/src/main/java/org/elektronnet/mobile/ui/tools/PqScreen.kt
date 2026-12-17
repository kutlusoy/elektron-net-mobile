package org.elektronnet.mobile.ui.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import org.elektronnet.mobile.R
import org.elektronnet.mobile.service.NodeHost
import org.elektronnet.mobile.ui.SecretField
import org.elektronnet.mobile.ui.SecureWindow
import org.elektronnet.mobile.wallet.Amount
import org.elektronnet.mobile.wallet.PqBalance
import org.elektronnet.mobile.wallet.PqException
import org.elektronnet.mobile.wallet.PqFailure

@Composable
fun PqScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var balance by remember { mutableStateOf<PqBalance?>(null) }
    var address by remember { mutableStateOf("") }
    var recipient by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var feeRate by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var seed by remember { mutableStateOf("") }
    var seedInput by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    var done by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    SecureWindow()

    LaunchedEffect(refresh) {
        balance = withContext(Dispatchers.IO) { runCatching { NodeHost.pqWallet()?.balance() }.getOrNull() }
    }

    // runs a wallet call with the passphrase, which is cleared in the field as soon as the call starts
    fun run(action: (org.elektronnet.mobile.wallet.PqWallet, String) -> Unit) {
        busy = true
        error = null
        done = null
        val pass = passphrase
        passphrase = ""
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { action(NodeHost.pqWallet() ?: throw PqException(PqFailure.NodeNotReady), pass) }
            }
            busy = false
            result.onFailure { error = pqErrorText((it as? PqException)?.failure ?: PqFailure.Unknown) }
            refresh++
        }
    }

    ToolPage(stringResource(R.string.pq_title), onBack) {
        Hint(stringResource(R.string.pq_intro))
        balance?.let { Text(stringResource(R.string.pq_balance, Amount.display(it.totalLep), Amount.unitSymbol()), style = MaterialTheme.typography.titleMedium) }
        SecretField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = { Text(stringResource(R.string.fr_pass_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
            run { wallet, pass -> address = wallet.newAddress(pass) }
        }) { Text(stringResource(R.string.pq_new_address)) }
        if (address.isNotEmpty()) {
            Text(address, fontFamily = FontFamily.Monospace)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { copyText(context, "address", address) }) { Text(stringResource(R.string.action_copy)) }
                Button(onClick = { shareText(context, address) }) { Text(stringResource(R.string.action_share)) }
            }
        }
        OutlinedTextField(value = recipient, onValueChange = { recipient = it; error = null }, label = { Text(stringResource(R.string.tx_address)) }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            value = amount,
            onValueChange = { amount = it; error = null },
            label = { Text(stringResource(R.string.send_amount_title)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = feeRate,
            onValueChange = { feeRate = it; error = null },
            label = { Text(stringResource(R.string.send_fee_custom_label)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        error?.let { ErrorText(stringResource(it)) }
        done?.let { Text(stringResource(R.string.pq_sent, it), style = MaterialTheme.typography.titleMedium) }
        val lep = Amount.parseIn(Amount.unit, amount, allowComma = true)
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy && recipient.isNotBlank() && lep != null && passphrase.isNotEmpty(),
            onClick = {
                val rate = feeRate.trim().replace(',', '.').takeIf { it.isNotEmpty() }?.let { runCatching { BigDecimal(it) }.getOrNull() }
                run { wallet, pass -> done = wallet.send(recipient, lep ?: 0L, rate, false, pass).txid }
            },
        ) { Text(stringResource(R.string.pq_send_action)) }

        Hint(stringResource(R.string.pq_seed_warn))
        OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy && passphrase.isNotEmpty(), onClick = {
            run { wallet, pass -> seed = wallet.exportSeed(pass) }
        }) { Text(stringResource(R.string.pq_seed_show)) }
        if (seed.isNotEmpty()) Text(seed, fontFamily = FontFamily.Monospace)
        OutlinedTextField(value = seedInput, onValueChange = { seedInput = it; error = null }, label = { Text(stringResource(R.string.pq_seed_import)) }, modifier = Modifier.fillMaxWidth())
        OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy && seedInput.isNotBlank() && passphrase.isNotEmpty(), onClick = {
            val value = seedInput
            seedInput = ""
            run { wallet, pass -> wallet.importSeed(value, pass) }
        }) { Text(stringResource(R.string.pq_seed_import)) }
    }
}

private fun pqErrorText(failure: PqFailure): Int = when (failure) {
    PqFailure.NotActive -> R.string.pq_err_not_active
    PqFailure.InvalidAddress, PqFailure.ForeignNetwork -> R.string.send_recipient_invalid
    PqFailure.InvalidAmount -> R.string.send_amount_title
    PqFailure.InsufficientFunds -> R.string.pq_err_funds
    PqFailure.WrongPassphrase -> R.string.send_err_passphrase
    PqFailure.NodeNotReady -> R.string.fr_err_node
    PqFailure.NoSeed -> R.string.pq_err_seed
    PqFailure.Rejected, PqFailure.Unknown -> R.string.send_err_unknown
}

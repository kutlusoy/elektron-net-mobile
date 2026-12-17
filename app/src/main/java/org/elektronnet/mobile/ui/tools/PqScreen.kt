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

// state of the PQ page, kept apart from the node calls so the page can be previewed and tested
class PqFormState {
    var balance by mutableStateOf<PqBalance?>(null)
    var address by mutableStateOf("")
    var recipient by mutableStateOf("")
    var amount by mutableStateOf("")
    var feeRate by mutableStateOf("")
    var passphrase by mutableStateOf("")
    var seed by mutableStateOf("")
    var seedInput by mutableStateOf("")
    var error by mutableStateOf<Int?>(null)
    var done by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
}

class PqActions(
    val onNewAddress: () -> Unit,
    val onSend: (Long, BigDecimal?) -> Unit,
    val onShowSeed: () -> Unit,
    val onImportSeed: () -> Unit,
    val onRestoreFromWallet: () -> Unit = {},
)

@Composable
fun PqScreen(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val form = remember { PqFormState() }
    var refresh by remember { mutableStateOf(0) }
    SecureWindow()

    LaunchedEffect(refresh) {
        form.balance = withContext(Dispatchers.IO) { runCatching { NodeHost.pqWallet()?.balance() }.getOrNull() }
    }

    // runs a wallet call with the passphrase, which is cleared in the field as soon as the call starts
    fun run(action: (org.elektronnet.mobile.wallet.PqWallet, String) -> Unit) {
        form.busy = true
        form.error = null
        form.done = null
        val pass = form.passphrase
        form.passphrase = ""
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { action(NodeHost.pqWallet() ?: throw PqException(PqFailure.NodeNotReady), pass) }
            }
            form.busy = false
            result.onFailure { form.error = pqFailureText((it as? PqException)?.failure ?: PqFailure.Unknown) }
            refresh++
        }
    }

    PqContent(
        form,
        PqActions(
            onNewAddress = { run { wallet, pass -> form.address = wallet.newAddress(pass) } },
            onSend = { lep, rate -> run { wallet, pass -> form.done = wallet.send(form.recipient, lep, rate, false, pass).txid } },
            onShowSeed = { run { wallet, pass -> form.seed = wallet.exportSeed(pass) } },
            onRestoreFromWallet = { run { wallet, pass -> wallet.restoreFromWalletKey(pass) } },
            onImportSeed = {
                val value = form.seedInput
                form.seedInput = ""
                run { wallet, pass -> wallet.importSeed(value, pass) }
            },
        ),
        onBack,
    )
}

@Composable
fun PqContent(form: PqFormState, actions: PqActions, onBack: () -> Unit) {
    val context = LocalContext.current
    ToolPage(stringResource(R.string.pq_title), onBack) {
        Hint(stringResource(R.string.pq_intro))
        form.balance?.let { Text(stringResource(R.string.pq_balance, Amount.display(it.totalLep), Amount.unitSymbol()), style = MaterialTheme.typography.titleMedium) }
        SecretField(
            value = form.passphrase,
            onValueChange = { form.passphrase = it },
            label = { Text(stringResource(R.string.fr_pass_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !form.busy, onClick = actions.onNewAddress) { Text(stringResource(R.string.pq_new_address)) }
        if (form.address.isNotEmpty()) {
            Text(form.address, fontFamily = FontFamily.Monospace)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { copyText(context, "address", form.address) }) { Text(stringResource(R.string.action_copy)) }
                Button(onClick = { shareText(context, form.address) }) { Text(stringResource(R.string.action_share)) }
            }
        }
        OutlinedTextField(value = form.recipient, onValueChange = { form.recipient = it; form.error = null }, label = { Text(stringResource(R.string.tx_address)) }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            value = form.amount,
            onValueChange = { form.amount = it; form.error = null },
            label = { Text(stringResource(R.string.send_amount_title)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = form.feeRate,
            onValueChange = { form.feeRate = it; form.error = null },
            label = { Text(stringResource(R.string.send_fee_custom_label)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        form.error?.let { ErrorText(stringResource(it)) }
        form.done?.let { Text(stringResource(R.string.pq_sent, it), style = MaterialTheme.typography.titleMedium) }
        val lep = Amount.parseIn(Amount.unit, form.amount, allowComma = true)
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = !form.busy && form.recipient.isNotBlank() && lep != null && form.passphrase.isNotEmpty(),
            onClick = {
                val rate = form.feeRate.trim().replace(',', '.').takeIf { it.isNotEmpty() }?.let { runCatching { BigDecimal(it) }.getOrNull() }
                actions.onSend(lep ?: 0L, rate)
            },
        ) { Text(stringResource(R.string.pq_send_action)) }

        Hint(stringResource(R.string.pq_seed_warn))
        OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !form.busy && form.passphrase.isNotEmpty(), onClick = actions.onShowSeed) { Text(stringResource(R.string.pq_seed_show)) }
        if (form.seed.isNotEmpty()) Text(form.seed, fontFamily = FontFamily.Monospace)
        OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !form.busy && form.passphrase.isNotEmpty(), onClick = actions.onRestoreFromWallet) { Text(stringResource(R.string.pq_restore_wallet)) }
        Text(stringResource(R.string.pq_restore_wallet_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(value = form.seedInput, onValueChange = { form.seedInput = it; form.error = null }, label = { Text(stringResource(R.string.pq_seed_import)) }, modifier = Modifier.fillMaxWidth())
        OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !form.busy && form.seedInput.isNotBlank() && form.passphrase.isNotEmpty(), onClick = actions.onImportSeed) { Text(stringResource(R.string.pq_seed_import_action)) }
    }
}

internal fun pqFailureText(failure: PqFailure): Int = when (failure) {
    PqFailure.NotActive -> R.string.pq_err_not_active
    PqFailure.InvalidAddress, PqFailure.ForeignNetwork -> R.string.send_recipient_invalid
    PqFailure.InvalidAmount -> R.string.send_amount_title
    PqFailure.InsufficientFunds -> R.string.pq_err_funds
    PqFailure.WrongPassphrase -> R.string.send_err_passphrase
    PqFailure.NodeNotReady -> R.string.fr_err_node
    PqFailure.NoSeed -> R.string.pq_err_seed
    PqFailure.Rejected, PqFailure.Unknown -> R.string.send_err_unknown
}

package io.github.realtvop.pixelcardemulator

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

// Standard Locale action protocol, also supported by Tasker and Automate.
private const val EditSetting = "com.twofortyfouram.locale.intent.action.EDIT_SETTING"
private const val FireSetting = "com.twofortyfouram.locale.intent.action.FIRE_SETTING"
private const val ExtraBundle = "com.twofortyfouram.locale.intent.extra.BUNDLE"
private const val ExtraBlurb = "com.twofortyfouram.locale.intent.extra.BLURB"
private const val ExtraTimeout = "net.dinglisch.android.tasker.extras.REQUESTED_TIMEOUT"
private const val ExtraVariables = "net.dinglisch.android.tasker.extras.VARIABLES"
private const val ResultFailed = Activity.RESULT_FIRST_USER + 1
private const val TokenKey = "authorization"
private const val DefaultAction = "default"
private const val DeactivateAction = "deactivate"
private const val CardPrefix = "card:"

private data class AutomationChoice(val action: String, val label: String)

/** The host receives an opaque capability, never a card UID or a writable NFC command. */
private class AutomationAuthorizations(context: Context) {
    private val preferences = context.getSharedPreferences("automation_authorizations", Context.MODE_PRIVATE)

    fun resolve(token: String?, host: String?): String? {
        if (token == null || token.length != 36) return null
        val entry = preferences.getString(token, null) ?: return null

        if (host != null && entry.substringBefore('\n') != host) return null
        return entry.substringAfter('\n', "")
    }

    fun authorize(host: String, action: String, previousToken: String?): String {
        if (previousToken != null && resolve(previousToken, host) == action) {
            return previousToken
        }

        val token = UUID.randomUUID().toString()
        check(preferences.edit().putString(token, "$host\n$action").commit())
        return token
    }

    fun revokeAll() {
        check(preferences.edit().clear().commit())
    }
}

private fun Intent.authorizationToken(): String? = runCatching {
    getBundleExtra(ExtraBundle)?.getString(TokenKey)
}.getOrNull()

/** Opened by the automation host using startActivityForResult. */
class AutomationConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)

        val host = callingPackage
        if (intent.action != EditSetting || host == null) {
            finish()
            return
        }

        val authorizations = AutomationAuthorizations(this)
        val previousToken = intent.authorizationToken()
        val choices = buildList {
            add(AutomationChoice(DeactivateAction, getString(R.string.automation_deactivate)))
            add(AutomationChoice(DefaultAction, getString(R.string.automation_default)))
            CardStore(this@AutomationConfigActivity).loadCards().forEach { card ->
                add(AutomationChoice(CardPrefix + card.id, getString(R.string.automation_activate, card.name)))
            }
        }
        val previousAction = authorizations.resolve(previousToken, host)
            ?.takeIf { action -> choices.any { it.action == action } }

        enableEdgeToEdge()
        setContent {
            PixelCardTheme {
                var selection by rememberSaveable { mutableStateOf(previousAction) }
                var confirmReset by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf(false) }

                Surface(Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(stringResource(R.string.automation_title), style = MaterialTheme.typography.headlineSmall)
                        Text(stringResource(R.string.automation_description, host))

                        LazyColumn(Modifier.weight(1f)) {
                            items(choices, key = { it.action }) { choice ->
                                Row(
                                    modifier = Modifier.fillMaxWidth()
                                        .selectable(
                                            selected = selection == choice.action,
                                            onClick = { selection = choice.action },
                                            role = Role.RadioButton,
                                        )
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    RadioButton(selected = selection == choice.action, onClick = null)
                                    Text(choice.label)
                                }
                            }
                        }

                        TextButton(onClick = { confirmReset = true }) {
                            Text(stringResource(R.string.automation_reset))
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = { finish() }) {
                                Text(stringResource(R.string.cancel))
                            }
                            Button(
                                enabled = choices.any { it.action == selection },
                                onClick = {
                                    val choice = choices.find { it.action == selection }
                                    if (choice != null) {
                                        runCatching {
                                            val token = authorizations.authorize(host, choice.action, previousToken)
                                            val result = Intent()
                                                .putExtra(ExtraBundle, Bundle().apply { putString(TokenKey, token) })
                                                .putExtra(ExtraBlurb, choice.label)
                                                .putExtra(ExtraTimeout, 45_000)
                                            setResult(RESULT_OK, result)
                                            finish()
                                        }.onFailure { error = true }
                                    }
                                },
                            ) {
                                Text(stringResource(R.string.save))
                            }
                        }
                    }
                }

                if (confirmReset) {
                    AlertDialog(
                        onDismissRequest = { confirmReset = false },
                        title = { Text(stringResource(R.string.automation_reset)) },
                        text = { Text(stringResource(R.string.automation_reset_message)) },
                        confirmButton = {
                            TextButton(onClick = {
                                confirmReset = false
                                runCatching { authorizations.revokeAll() }.onFailure { error = true }
                            }) { Text(stringResource(R.string.ok)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmReset = false }) {
                                Text(stringResource(R.string.cancel))
                            }
                        },
                    )
                }

                if (error) {
                    AlertDialog(
                        onDismissRequest = { error = false },
                        text = { Text(stringResource(R.string.automation_save_failed)) },
                        confirmButton = {
                            TextButton(onClick = { error = false }) {
                                Text(stringResource(R.string.ok))
                            }
                        },
                    )
                }
            }
        }
    }
}

class AutomationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != FireSetting) return

        val action = AutomationAuthorizations(context)
            .resolve(intent.authorizationToken(), sentFromPackage)
        if (action == null) {
            fail(context.getString(R.string.automation_invalid))
            return
        }

        // Refuse overlapping requests rather than queue NFC changes past the host's timeout.
        if (!running.compareAndSet(false, true)) {
            fail(context.getString(R.string.automation_busy))
            return
        }

        val ordered = isOrderedBroadcast
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            try {
                val controller = CardController(app)
                when {
                    action == DefaultAction -> controller.activateDefault()
                    action == DeactivateAction -> controller.deactivate()
                    action.startsWith(CardPrefix) -> controller.activate(action.removePrefix(CardPrefix))
                    else -> throw NfcEmulationException(app.getString(R.string.automation_invalid))
                }
                if (ordered) pending.resultCode = Activity.RESULT_OK
            } catch (error: Throwable) {
                Log.w("AutomationReceiver", "Automation action failed")
                if (ordered) {
                    pending.setResult(ResultFailed, null, errorExtras(error.message ?: app.getString(R.string.nfc_operation_failed)))
                }
            } finally {
                running.set(false)
                pending.finish()
            }
        }.start()
    }

    private fun fail(message: String) {
        if (isOrderedBroadcast) setResult(ResultFailed, null, errorExtras(message))
    }

    private fun errorExtras(message: String) = Bundle().apply {
        putBundle(ExtraVariables, Bundle().apply { putString("%errmsg", message) })
    }

    private companion object {
        val running = AtomicBoolean(false)
    }
}

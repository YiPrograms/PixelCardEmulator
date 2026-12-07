package io.github.realtvop.pixelcardemulator

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import java.util.concurrent.locks.ReentrantLock

/** Serializes card changes from the UI, tile, picker and automation plugin. */
internal class CardController(
    context: Context,
    private val emulator: NfcEmulationCoordinator = NfcEmulationCoordinator(context),
) {
    private val context = context.applicationContext
    private val store = CardStore(context)

    fun activate(cardId: String, previousVersion: SavedCard? = null) = withOperation {
        val card = store.loadCards().find { it.id == cardId }
            ?: throw NfcEmulationException(context.getString(R.string.automation_card_missing))

        activateCard(card, previousVersion)
    }

    fun activateDefault() = withOperation {
        val card = store.loadCards().find { it.id == store.loadDefaultCardId() }
            ?: throw NfcEmulationException(context.getString(R.string.automation_default_missing))

        activateCard(card)
    }

    fun deactivate() = withOperation {
        if (emulator.hasPendingRestore || store.loadActiveCardId() != null) {
            emulator.deactivate()
        }
        store.saveActiveCardId(null)
    }

    private fun activateCard(card: SavedCard, previousVersion: SavedCard? = null) {
        if (emulator.requiresExperimentalRawConsent) {
            throw ExperimentalRawConsentRequiredException(context.getString(R.string.raw_consent_required))
        }

        val activeId = store.loadActiveCardId()
        val previous = previousVersion?.takeIf { it.id == activeId }
            ?: store.loadCards().find { it.id == activeId }

        try {
            emulator.activate(card.uid.hexToBytes())
            store.saveActiveCardId(card.id)
        } catch (error: Throwable) {
            runCatching {
                if (previous != null) {
                    emulator.activate(previous.uid.hexToBytes())
                    store.saveActiveCardId(previous.id)

                    if (previousVersion != null && previous.id == card.id) {
                        store.saveCards(store.loadCards().map { if (it.id == previous.id) previous else it })
                    }
                } else {
                    if (emulator.hasPendingRestore) emulator.deactivate()
                    store.saveActiveCardId(null)
                }
            }.exceptionOrNull()?.let(error::addSuppressed)

            throw error
        }
    }

    private fun withOperation(operation: () -> Unit) {
        if (!operationLock.tryLock()) {
            throw NfcEmulationException(context.getString(R.string.automation_busy))
        }

        try {
            if (context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
                throw NfcEmulationException(context.getString(R.string.permission_required))
            }
            if (!emulator.isSupported) {
                throw NfcEmulationException(context.getString(R.string.uid_emulation_unsupported))
            }

            operation()
        } finally {
            operationLock.unlock()
            runCatching { PixelCardTileService.requestTileUpdate(context) }
        }
    }

    private companion object {
        val operationLock = ReentrantLock()
    }
}

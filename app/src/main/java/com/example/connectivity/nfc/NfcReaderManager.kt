package com.example.connectivity.nfc

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.provider.Settings
import com.example.model.PairingPayload

/**
 * Modern Android NFC Reader Mode controller (replaces deprecated Android Beam).
 * Connects to a nearby JAAS SHARE HCE receiver, retrieves a short-lived pairing token,
 * validates expiry and replay protection, and hands off to the existing socket transfer engine.
 */
object NfcReaderManager {

    private const val READER_FLAGS =
        NfcAdapter.FLAG_READER_NFC_A or
            NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK

    fun enableTapToPairReader(
        activity: Activity,
        onDevicePaired: (PairingPayload) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        val adapter = runCatching { NfcAdapter.getDefaultAdapter(activity) }.getOrNull() ?: return false
        if (!runCatching { adapter.isEnabled }.getOrDefault(false)) return false

        val callback = NfcAdapter.ReaderCallback { tag: Tag ->
            handleDiscoveredTag(
                tag = tag,
                activity = activity,
                onDevicePaired = onDevicePaired,
                onError = onError
            )
        }

        return runCatching {
            adapter.enableReaderMode(activity, callback, READER_FLAGS, null)
            true
        }.getOrDefault(false)
    }

    fun disableTapToPairReader(activity: Activity) {
        val adapter = runCatching { NfcAdapter.getDefaultAdapter(activity) }.getOrNull() ?: return
        runCatching { adapter.disableReaderMode(activity) }
    }

    fun openNfcSettings(context: Context) {
        val intent = Intent(Settings.ACTION_NFC_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    private fun handleDiscoveredTag(
        tag: Tag,
        activity: Activity,
        onDevicePaired: (PairingPayload) -> Unit,
        onError: (String) -> Unit
    ) {
        val isoDep = IsoDep.get(tag) ?: return
        try {
            isoDep.connect()
            isoDep.timeout = 3500

            val selectCmd = buildSelectAidApdu(JaasNfcHceService.JAAS_AID_BYTES)
            val selectResp = isoDep.transceive(selectCmd)
            if (!isSuccessStatus(selectResp)) {
                activity.runOnUiThread {
                    onError("Open Receive Files on the other phone and tap again")
                }
                return
            }

            val tokenResp = isoDep.transceive(JaasNfcHceService.CMD_GET_PAIRING_TOKEN)
            if (!isSuccessStatus(tokenResp) || tokenResp.size <= 2) {
                activity.runOnUiThread {
                    onError("Receiver is not ready to pair")
                }
                return
            }

            val payloadBytes = tokenResp.copyOfRange(0, tokenResp.size - 2)
            val parsed = NfcPairingTokenStore.parseAndValidateToken(payloadBytes)
            activity.runOnUiThread {
                parsed.onSuccess { payload ->
                    onDevicePaired(payload)
                }.onFailure { err ->
                    onError(err.message ?: "Unable to connect via NFC")
                }
            }
        } catch (_: Exception) {
            activity.runOnUiThread {
                onError("Hold phones together slightly longer to connect")
            }
        } finally {
            runCatching { isoDep.close() }
        }
    }

    private fun buildSelectAidApdu(aid: ByteArray): ByteArray {
        val header = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, aid.size.toByte())
        return header + aid + byteArrayOf(0x00)
    }

    private fun isSuccessStatus(response: ByteArray?): Boolean {
        if (response == null || response.size < 2) return false
        val sw1 = response[response.size - 2]
        val sw2 = response[response.size - 1]
        return sw1 == 0x90.toByte() && sw2 == 0x00.toByte()
    }
}

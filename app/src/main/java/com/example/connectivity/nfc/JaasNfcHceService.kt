package com.example.connectivity.nfc

import android.nfc.cardemulation.HostApduService
import android.os.Bundle

/**
 * Android NFC Host Card Emulation (HCE) service for JAAS SHARE Tap-to-Share.
 * Only serves a short-lived pairing token while Receiver Mode and NFC Tap-to-Share are active.
 * File payloads are NEVER sent through NFC; NFC only initiates secure pairing for the existing socket engine.
 */
class JaasNfcHceService : HostApduService() {

    companion object {
        // ISO 7816-4 AID: F0 + ASCII "JAASSHARE"
        val JAAS_AID_BYTES: ByteArray = byteArrayOf(
            0xF0.toByte(), 0x4A, 0x41, 0x41, 0x53, 0x53, 0x48, 0x41, 0x52, 0x45
        )
        // Custom APDU command to fetch the ephemeral pairing token
        val CMD_GET_PAIRING_TOKEN: ByteArray = byteArrayOf(
            0x80.toByte(), 0xCA.toByte(), 0x00, 0x00, 0x00
        )

        val SW_OK: ByteArray = byteArrayOf(0x90.toByte(), 0x00)
        val SW_CONDITIONS_NOT_SATISFIED: ByteArray = byteArrayOf(0x69, 0x85.toByte())
        val SW_INS_NOT_SUPPORTED: ByteArray = byteArrayOf(0x6D, 0x00)
    }

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        if (commandApdu == null || commandApdu.size < 4) {
            return SW_INS_NOT_SUPPORTED
        }

        // 1. Handle SELECT AID (00 A4 04 00 <len> <AID>)
        if (isSelectAidCommand(commandApdu)) {
            val active = NfcPairingTokenStore.buildCurrentReceiverTokenBytes() != null
            return if (active) SW_OK else SW_CONDITIONS_NOT_SATISFIED
        }

        // 2. Handle GET_PAIRING_TOKEN (80 CA 00 00)
        if (commandApdu[0] == 0x80.toByte() && commandApdu[1] == 0xCA.toByte()) {
            val tokenBytes = NfcPairingTokenStore.buildCurrentReceiverTokenBytes()
                ?: return SW_CONDITIONS_NOT_SATISFIED
            return tokenBytes + SW_OK
        }

        return SW_INS_NOT_SUPPORTED
    }

    override fun onDeactivated(reason: Int) {
        // Nothing sensitive held in HCE service instance
    }

    private fun isSelectAidCommand(apdu: ByteArray): Boolean {
        if (apdu.size < 5 + JAAS_AID_BYTES.size) return false
        if (apdu[0] != 0x00.toByte() || apdu[1] != 0xA4.toByte() || apdu[2] != 0x04.toByte()) {
            return false
        }
        val lc = apdu[4].toInt() and 0xFF
        if (lc != JAAS_AID_BYTES.size) return false
        for (i in JAAS_AID_BYTES.indices) {
            if (apdu[5 + i] != JAAS_AID_BYTES[i]) return false
        }
        return true
    }
}

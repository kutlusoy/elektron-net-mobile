package org.elektronnet.mobile.wallet

import org.junit.Assert.assertEquals
import org.junit.Test

class AddressCheckPqTest {
    private val check = AddressCheck(testnet = false)

    @Test
    fun recognizesPostQuantumAddresses() {
        val pq = Bech32.encode("be", 2, ByteArray(40) { it.toByte() })
        assertEquals(AddressKind.PostQuantum, check.classify(pq))
    }

    @Test
    fun otherProgramsStayNative() {
        assertEquals(AddressKind.Native, check.classify(Bech32.encode("be", 0, ByteArray(20))))
        assertEquals(AddressKind.Native, check.classify(Bech32.encode("be", 2, ByteArray(32))))
    }

    @Test
    fun otherNetworkStaysForeign() {
        assertEquals(AddressKind.ForeignNetwork("tbe"), check.classify(Bech32.encode("tbe", 2, ByteArray(40))))
    }
}

package com.ks.streamflix.plugins.qrpairing

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The QR code encoder against ISO/IEC 18004: published codeword vectors, the standard's format and
 * version tables, and whole codes equal, module for module, to those Apple's CoreImage encoder
 * (CIQRCodeGenerator, level M, byte mode) makes of the same text with the same mask.
 */
class QrCodeTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun errorCorrectionMatchesThePublishedVectors() {
        // ISO/IEC 18004 annex I: "01234567", version 1-M.
        assertContentEquals(
            bytes(0xA5, 0x24, 0xD4, 0xC1, 0xED, 0x36, 0xC7, 0x87, 0x2C, 0x55),
            QrCode.errorCorrection(bytes(0x10, 0x20, 0x0C, 0x56, 0x61, 0x80, 0xEC, 0x11, 0xEC, 0x11, 0xEC, 0x11, 0xEC, 0x11, 0xEC, 0x11), 10),
        )
        // "HELLO WORLD", version 1-M.
        assertContentEquals(
            bytes(196, 35, 39, 119, 235, 215, 231, 226, 93, 23),
            QrCode.errorCorrection(bytes(32, 91, 11, 120, 209, 114, 220, 77, 67, 64, 236, 17, 236, 17, 236, 17), 10),
        )
    }

    @Test fun formatAndVersionBitsMatchTheStandardsTables() {
        assertEquals(listOf(0x5412, 0x5125, 0x5E7C, 0x5B4B, 0x45F9, 0x40CE, 0x4F97, 0x4AA0), (0..7).map(QrCode::formatBits))
        assertEquals(listOf(0x07C94, 0x085BC, 0x09A99, 0x0A4D3, 0x0BBF6, 0x0C762, 0x0D847, 0x0E60D, 0x0F928), (7..15).map(QrCode::versionBits))
    }

    @Test fun byteCapacityMatchesTheStandardsTableForLevelM() {
        assertEquals(listOf(14, 26, 42, 62, 84, 106, 122, 152, 180, 213, 251, 287, 331, 362, 412), (1..QrCode.MAX_VERSION).map(QrCode::capacity))
        (1..QrCode.MAX_VERSION).forEach { version ->
            val full = QrCode.encode(ByteArray(QrCode.capacity(version)) { 'a'.code.toByte() })
            assertEquals(version, full.version)
            assertEquals(version * 4 + 17, full.size)
        }
        assertFailsWith<IllegalArgumentException> { QrCode.encode(ByteArray(413)) }
    }

    private fun rows(code: QrCode) = (0 until code.size).map { y -> (0 until code.size).joinToString("") { x -> if (code[y, x]) "1" else "0" } }

    @Test fun aSmallCodeEqualsCoreImages() {
        val expected = """
111111101110001111111
100000100110101000001
101110101110101011101
101110100010101011101
101110100101101011101
100000101100001000001
111111101010101111111
000000000011100000000
101000110001000100101
010000010100101011001
100111101000100010101
111010011101010011010
101111110011100110011
000000001101100010011
111111101000111010001
100000100110010011001
101110100001000111000
101110100010110110000
101110101010101011011
100000100001110011000
111111101001100100001
        """.trimIndent().lines()
        assertEquals(expected, rows(QrCode.encode("qesbzrbkpushqk".toByteArray(), mask = 1)))
    }

    /** Several blocks and the version bits (versions 8, 10 and 15), compared by the matrix's SHA-256. */
    @Test fun largerCodesEqualCoreImages() {
        listOf(
            Triple(
                "aztvysfjcxjpsgaxgxuwqsfgtyhximbtbskptpzzdrgbcumwrvicvoulrpomheplnbvvjgbvosevtnififadnjshwvscipjclhko" +
                "ajenzzuflrbwurfcvwdoxpkmzjtqmqzstfqzggomvbfuicyaozqs",
                2, "4de89c1973c76796ed90ea3e42fa8c6b02e44696ac50d7be02c9ce3634e7cbb4",
            ),
            Triple(
                "pnzqocbtcngsxltvkssgzsikfbazmnszxbwjqqojypllgttfhqfqslcujmikfzjtkofhbboagbtamroylesbmkzoisrqxkbabccg" +
                "qcjtrlyogndqeqvlkfzihmnozaajoxfnkxkmocrjzhmlzrzcpdtumgpoyqcqnfvmvryxzlrojwhlbojfgccjueslwqpyyazpavrw" +
                "vpiqtvpixcdzc",
                2, "9d8c2d1393e41cfde54dd33000ba791171194ff2bba15004928b6238c945b67f",
            ),
            Triple(
                "fcywtiatlhjrmfczqtamxeammcenieqzliwxfbgnhsuidbliilfxnrigjtmhllpatwiesnabwcnzcgkklqfkbbsndqcommjbhxwz" +
                "podebgwencuoagfvwzhxjgtekrpxbuxmqbglodnaszzzcdanvoyfjtuwezbhiwirjyudckyxcvvpyqvtczuuumhogblchlzwkxwr" +
                "wivvkybxezmxlpucazfmnsipvdrrydimgcqsmpmohgxrfyyswnnbqaoawbmkdkbmktdisqiadkdamghcgezzxrbeaxtkohknpvns" +
                "cmvshgltigodvymmydfsxlvsrcmkxloyprgzahnzqktsyovepnoybefsivuzbteogfqyzstxiropcvpcfdfiywabujukseuwrmhi" +
                "gwgbzzahxcdn",
                2, "124bc947412a27a122ff7299318e0bcb5971a6466009b99b80179bed386090a8",
            ),
        ).forEach { (text, mask, hash) ->
            val matrix = rows(QrCode.encode(text.toByteArray(), mask)).joinToString(",")
            assertEquals(hash, MessageDigest.getInstance("SHA-256").digest(matrix.toByteArray()).joinToString("") { "%02x".format(it) }, "${text.length} bytes")
        }
    }
}

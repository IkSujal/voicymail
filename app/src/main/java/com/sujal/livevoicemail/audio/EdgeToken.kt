package com.sujal.livevoicemail.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

/** Edge Read Aloud v2 protocol constants and test vectors follow edge-tts 7.4.2. */
internal object EdgeToken {
    const val CLIENT = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private val initial = longArrayOf(
        0x6A09E667, 0xBB67AE85, 0x3C6EF372, 0xA54FF53A, 0x510E527F, 0x9B05688C,
        0x1F83D9AB, 0x5BE0CD19,
    ).map { it.toInt() }.toIntArray()
    private val prefixState = longArrayOf(
        0xFD9FBEA2, 0x91243CE7, 0xBE499094, 0xCD2E1E0A, 0x6C006F49, 0x04BD35AB,
        0xFEB0A7E4, 0x03EFFBD2,
    ).map { it.toInt() }.toIntArray()
    private val schedule = longArrayOf(
        0xEB24BF9E, 0x1558691F, 0xA0C09EE2, 0x0CFA32BA, 0xA622EE8C, 0xD1DD9491,
        0xC0DD25A0, 0xF9E70AB6, 0xF0C31573, 0x7058CE4E, 0x7188E606, 0x00E5AB33,
        0xD258B060, 0x72766564,
    ).map { it.toInt() }.toIntArray()
    private val rounds = longArrayOf(
        0x428A2F98, 0x71374491, 0xB5C0FBCF, 0xE9B5DBA5, 0x3956C25B, 0x59F111F1,
        0x923F82A4, 0xAB1C5ED5, 0xD807AA98, 0x12835B01, 0x243185BE, 0x550C7DC3,
        0x72BE5D74, 0x80DEB1FE, 0x9BDC06A7, 0xC19BF174, 0xE49B69C1, 0xEFBE4786,
        0x0FC19DC6, 0x240CA1CC, 0x2DE92C6F, 0x4A7484AA, 0x5CB0A9DC, 0x76F988DA,
        0x983E5152, 0xA831C66D, 0xB00327C8, 0xBF597FC7, 0xC6E00BF3, 0xD5A79147,
        0x06CA6351, 0x14292967, 0x27B70A85, 0x2E1B2138, 0x4D2C6DFC, 0x53380D13,
        0x650A7354, 0x766A0ABB, 0x81C2C92E, 0x92722C85, 0xA2BFE8A1, 0xA81A664B,
        0xC24B8B70, 0xC76C51A3, 0xD192E819, 0xD6990624, 0xF40E3585, 0x106AA070,
        0x19A4C116, 0x1E376C08, 0x2748774C, 0x34B0BCB5, 0x391C0CB3, 0x4ED8AA4A,
        0x5B9CCA4F, 0x682E6FF3, 0x748F82EE, 0x78A5636F, 0x84C87814, 0x8CC70208,
        0x90BEFFFA, 0xA4506CEB, 0xBEF9A3F7, 0xC67178F2,
    ).map { it.toInt() }.toIntArray()
    private val coefficients = longArrayOf(
        0xE82E91B1, 0xB32700D0, 0x44DE24C6, 0x88DFF51D, 0x3BEB65BC, 0x29514038,
        0xC89C5933, 0xB328CBDF, 0x8D1EC211, 0xD405B4D5, 0x314EF5D5, 0x26E55F3C,
        0xE92491B1, 0x607801C6, 0xF0A5B9D5, 0x82B2C1FB, 0x06064CF3, 0xFA51A3DA,
        0xDA79FA60, 0x207CC464, 0xBED20560, 0x3C3C74F3, 0x89F9C9F8, 0xD2D14B61,
        0x35FA38C6, 0xBB04A2C1, 0xCB49E3C6, 0xC5626167,
    ).map { it.toInt() }.toIntArray()

    fun generate(seconds: Long): String {
        val ticks = (seconds + 11_644_473_600L) / 300 * 3_000_000_000L
        val data = "$ticks$CLIENT".toByteArray()
        val digest = digest(data)
        return checksum(data, digest).hex() + "-" + digest.hex()
    }

    private fun ByteArray.hex() = joinToString("") { "%02X".format(it) }

    // The first 57 bytes are represented by a partial SHA-256 state and schedule.
    private fun digest(data: ByteArray): ByteArray {
        val input = ByteBuffer.allocate(128).apply { position(57) }.put(data).put(0x80.toByte())
        input.putLong(120, (57L + data.size) * 8)
        val hash = initial.copyOf()
        repeat(2) { block ->
            val words = IntArray(64)
            for (i in 0..15) words[i] = input.getInt(block * 64 + i * 4)
            for (i in 16..63) {
                val x = words[i - 2]
                val y = words[i - 15]
                val s1 = x.rotateRight(17) xor x.rotateRight(19) xor (x ushr 10)
                val s0 = y.rotateRight(7) xor y.rotateRight(18) xor (y ushr 3)
                words[i] = s1 + s0 + words[i - 7] + words[i - 16]
                if (block == 0) when (i) {
                    16 -> words[i] = schedule[0] + (s1 xor 0x000B92C0)
                    in 17..28 -> words[i] += schedule[i - 16]
                    29 -> words[i] += schedule[13] + (s0 xor 0x059C0B80) - s0
                    30 -> words[i] += 0xC9DC06A7.toInt() - rounds[14]
                }
            }
            val state = if (block == 0) prefixState.copyOf() else hash.copyOf()
            for (i in (if (block == 0) 14 else 0)..63) {
                val a = state[0]
                val e = state[4]
                val k = if (block == 0 && i == 14) 0xC9DC06A7.toInt() else rounds[i]
                val t = state[7] + k + words[i] + (e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)) +
                    ((e and state[5]) xor (e.inv() and state[6]))
                val majority = (a and state[1]) or (state[2] and (a or state[1]))
                state.copyInto(state, 1, 0, 7)
                state[4] += t
                state[0] = t + majority + (a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22))
            }
            for (i in hash.indices) hash[i] += state[i]
        }
        return ByteBuffer.allocate(32).apply { asIntBuffer().put(hash) }.array()
    }

    // CS64 uses alternating keys with wrapping 32-bit arithmetic.
    private fun checksum(data: ByteArray, digest: ByteArray): ByteArray {
        val keys = ByteBuffer.wrap(digest).order(LITTLE_ENDIAN)
        val words = ByteBuffer.allocate(56).order(LITTLE_ENDIAN).apply { position(1) }.put(data)
        var swap = 0
        var swaps = 0
        var state = 0
        var sum = 0
        repeat(28) { i ->
            val even = i % 2 == 0
            val key = keys.getInt(i % 2 * 4) or 1
            val factor = key * 0x82893933.toInt()
            val term: Int
            val offset: Int
            if (i < 14) {
                term = coefficients[i * 2] * factor
                offset = coefficients[i * 2 + 1]
            } else {
                val word = words.getInt((i - 14) * 4)
                term = word * key + if (i == 14) 0xF2F90B1A.toInt() * factor else 0
                offset = word.rotateLeft(16) * (if (even) 0xEF0569FB else 0xC31713DB).toInt() +
                    if (i == 14) 0x0B1A0000 else 0
            }
            val q = (offset + term).rotateLeft(16) * if (even) 0x76F50F34 else 0x1881CE3C
            swap = q + q.rotateLeft(16) * if (even) 0xC3EFEA97.toInt() else 0x35BD1EC9
            swaps += swap
            state = state * key + term
            state = state.rotateLeft(16) * (if (even) 0xCF98B111 else 0xA27416F5).toInt()
            state = state.rotateLeft(16) * (if (even) 0x87085B9F else 0xD38396FF).toInt()
            state = state.rotateLeft(16) * if (even) 0x12CEB96D else 0x7C932B89
            state = state.rotateLeft(16) * if (even) 0x257E1D83 else 0xBFA49F69.toInt()
            sum += state
        }
        return ByteBuffer.allocate(8).order(LITTLE_ENDIAN).putInt(swap xor state).putInt(swaps xor sum).array()
    }
}

package ru.boboba.ryad

/**
 * Optional bridge to the reusable AArch64 board core.
 *
 * The game never depends on the native library being present. This matters for
 * JVM tests, x86 emulators, and builds made without the NDK. The native entry
 * point is deliberately small so the same C ABI can be reused outside Android.
 */
internal object NativeBoard {
    @Volatile
    private var loaded = loadLibrary()

    val isAvailable: Boolean
        get() = loaded

    private fun loadLibrary(): Boolean = try {
        System.loadLibrary("ryad_core")
        true
    } catch (_: LinkageError) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** Finds the first legal swap in the same row-major order as Game. */
    fun findFirstMove(cells: Array<VTile?>): IntArray? {
        if (!loaded || cells.size < N * N) return null
        val types = IntArray(N * N)
        val powers = IntArray(N * N)
        for (i in types.indices) {
            val tile = cells[i]
            types[i] = tile?.type ?: -1
            powers[i] = tile?.power ?: 0
        }
        return try {
            val encoded = nativeFindFirstMove(types, powers)
            if (encoded < 0) null else {
                val first = encoded ushr 8
                val second = encoded and 0xff
                intArrayOf(first / N, first % N, second / N, second % N)
            }
        } catch (_: LinkageError) {
            loaded = false
            null
        }
    }

    /** Exposed for other reusable callers that already have a compact board. */
    fun hasMatch(types: IntArray): Boolean {
        if (!loaded || types.size < N * N) return false
        return try {
            nativeHasMatch(types)
        } catch (_: LinkageError) {
            loaded = false
            false
        }
    }

    @JvmStatic
    private external fun nativeHasMatch(types: IntArray): Boolean

    @JvmStatic
    private external fun nativeFindFirstMove(types: IntArray, powers: IntArray): Int
}

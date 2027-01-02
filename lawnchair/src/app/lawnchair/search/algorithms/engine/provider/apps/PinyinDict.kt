package app.lawnchair.search.algorithms.engine.provider.apps

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.logging.Logger

/**
 * Lazy-loaded Mandarin Pinyin dictionary covering BMP CJK Unified Ideographs
 * (`U+4E00..U+9FFF`) plus `U+3007`, backed by `/app/lawnchair/search/pinyin_table.txt`
 * (derived from `mozillazg/pinyin-data`; see `LICENSE.pinyin-data`).
 *
 * Non-CJK labels exit early via [hasCjk] without loading the table.
 */
internal object PinyinDict {
    private const val BMP_START = 0x4E00
    private const val BMP_END = 0x9FFF
    private const val BMP_SIZE = BMP_END - BMP_START + 1
    private const val COMPAT_START = 0xF900
    private const val COMPAT_END = 0xFAFF
    private const val RESOURCE_PATH = "/app/lawnchair/search/pinyin_table.txt"

    private val LOGGER = Logger.getLogger(PinyinDict::class.java.name)
    private val LING = arrayOf("ling")

    private class Table(
        val index: ShortArray,
        val singleArrays: Array<Array<String>?>,
        val polyArrays: Array<Array<String>>,
    )

    private val table: Table by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { loadTable() }

    fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in BMP_START..BMP_END || code in COMPAT_START..COMPAT_END || ch == '\u3007'
    }

    fun hasCjk(text: CharSequence): Boolean {
        for (i in text.indices) {
            if (isCjk(text[i])) return true
        }
        return false
    }

    /**
     * Returns all toneless lowercase Mandarin Pinyin readings for [ch], or `null` if [ch]
     * is not a CJK character with a known reading.
     */
    fun getPinyins(ch: Char): Array<String>? {
        val code = ch.code
        if (code in BMP_START..BMP_END) {
            val t = table
            val entry = t.index[code - BMP_START].toInt()
            return when {
                entry > 0 -> t.singleArrays[entry]
                entry < 0 -> t.polyArrays[-entry - 1]
                else -> null
            }
        }
        if (ch == '\u3007') return LING
        return null
    }

    private fun loadTable(): Table {
        val stream = PinyinDict::class.java.getResourceAsStream(RESOURCE_PATH)
        if (stream == null) {
            LOGGER.warning("Pinyin dictionary resource not found at $RESOURCE_PATH")
            return Table(ShortArray(BMP_SIZE), arrayOfNulls(1), emptyArray())
        }

        val syllables = ArrayList<String>(448)
        val syllableIds = HashMap<String, Int>(600)
        fun idFor(syllable: String): Int {
            return syllableIds.getOrPut(syllable) {
                syllables.add(syllable)
                syllables.size
            }
        }

        val index = ShortArray(BMP_SIZE)
        val polyMap = HashMap<Int, ArrayList<Int>>(3072)

        fun attachReading(offset: Int, sid: Int) {
            val poly = polyMap[offset]
            if (poly != null) {
                if (sid !in poly) poly.add(sid)
                return
            }
            val existing = index[offset].toInt()
            when {
                existing == 0 -> index[offset] = sid.toShort()

                existing != sid -> {
                    polyMap[offset] = arrayListOf(existing, sid)
                    index[offset] = 0
                }
            }
        }

        stream.use { input ->
            BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).useLines { lines ->
                for (rawLine in lines) {
                    val line = rawLine.trim()
                    if (line.isEmpty() || line[0] == '#') continue
                    val colon = line.indexOf(':')
                    if (colon <= 0 || colon == line.lastIndex) continue

                    val syllable = line.substring(0, colon)
                    val sid = idFor(syllable)
                    val uAliasSid = if ('v' in syllable) idFor(syllable.replace('v', 'u')) else 0

                    for (i in (colon + 1) until line.length) {
                        val code = line[i].code
                        if (code !in BMP_START..BMP_END) continue
                        val offset = code - BMP_START
                        attachReading(offset, sid)
                        if (uAliasSid != 0) {
                            attachReading(offset, uAliasSid)
                        }
                    }
                }
            }
        }

        val singleArrays = arrayOfNulls<Array<String>>(syllables.size + 1)
        for (i in syllables.indices) {
            singleArrays[i + 1] = arrayOf(syllables[i])
        }

        val polyArrays = Array(polyMap.size) { emptyArray<String>() }
        var polyIdx = 0
        for ((offset, ids) in polyMap) {
            polyArrays[polyIdx] = Array(ids.size) { k -> syllables[ids[k] - 1] }
            index[offset] = (-(polyIdx + 1)).toShort()
            polyIdx++
        }

        return Table(index, singleArrays, polyArrays)
    }
}

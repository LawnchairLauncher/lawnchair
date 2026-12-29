package app.lawnchair.search.algorithms.engine.provider.apps

import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Syllable-boundary Mandarin Pinyin matcher for CJK app names.
 *
 * Supports full Pinyin (`weixin` -> 微信), initials (`wx`, `zgyh` -> 中国银行), digraph initials
 * (`zhshyh` -> 招商银行), partial prefixes (`weix`, `wxin`), spaced queries (`wei xin`),
 * polyphones (`wyyyy` -> 网易云音乐, `cq` -> 重庆), `v`/`u` aliases for `ü`, mixed CJK+Pinyin
 * (`微信jt`), and mixed Latin+Pinyin (`qqyy` -> QQ音乐).
 *
 * Pinyin scores are intentionally calibrated strictly below literal [AppMatcher] scores within
 * each [MatchType] tier so literal app names always win ties.
 */
internal object PinyinMatcher {
    private const val MAX_KEY_CACHE = 1024
    private const val MAX_QUERY_LEN = 64
    private const val MAX_UNITS = 128

    private const val NO_SCORE = -1
    private const val SCORE_EXACT_FULL = 0
    private const val SCORE_PREFIX_FULL = 1
    private const val SCORE_INITIALS_COMPLETE = 2
    private const val SCORE_INITIALS_PREFIX = 3
    private const val SCORE_MID_FULL = 4
    private const val SCORE_MID_INITIALS = 5

    private val keyCache = ConcurrentHashMap<String, PinyinKey>(256)

    private class Unit(
        val orig: Char,
        val readings: Array<String>?,
        val isWordStart: Boolean,
    ) {
        val isCjk: Boolean get() = readings != null
    }

    private class PinyinKey(
        val units: Array<Unit>,
        val firstCharMask: Long,
        val allCharMask: Long,
    )

    private class CompactQuery(
        val compact: String,
        val firstCharBit: Long,
        val asciiMask: Long,
    )

    fun match(appName: String, query: String): MatchResult {
        if (appName.isEmpty() || query.isBlank() || !PinyinDict.hasCjk(appName)) {
            return MatchResult(0f, MatchType.NO_MATCH)
        }
        val parsed = parseQuery(query) ?: return MatchResult(0f, MatchType.NO_MATCH)
        val key = getKey(appName)
        if ((key.allCharMask and parsed.asciiMask) != parsed.asciiMask) {
            return MatchResult(0f, MatchType.NO_MATCH)
        }
        if (parsed.firstCharBit != 0L && (key.firstCharMask and parsed.firstCharBit) == 0L) {
            return MatchResult(0f, MatchType.NO_MATCH)
        }

        val score = matchUnits(parsed.compact, key.units)
        return when (score) {
            SCORE_EXACT_FULL -> MatchResult(0.96f, MatchType.EXACT_MATCH)
            SCORE_PREFIX_FULL -> MatchResult(0.90f, MatchType.DIRECT_PREFIX)
            SCORE_INITIALS_COMPLETE -> MatchResult(0.875f, MatchType.INITIALS)
            SCORE_INITIALS_PREFIX -> MatchResult(0.87f, MatchType.INITIALS)
            SCORE_MID_FULL -> MatchResult(0.71f, MatchType.SUBSTRING)
            SCORE_MID_INITIALS -> MatchResult(0.70f, MatchType.SUBSTRING)
            else -> MatchResult(0f, MatchType.NO_MATCH)
        }
    }

    /**
     * Returns `true` only when [query] matches the complete full Pinyin of [appName] from start
     * to end (used for revealing hidden apps under the "if name typed" policy without revealing
     * them on partial prefixes, initials, or untrimmed whitespace).
     */
    fun isExactMatch(appName: String, query: String): Boolean {
        if (query.isEmpty() || query.trim() != query) return false
        return match(appName, query).type == MatchType.EXACT_MATCH
    }

    /**
     * Maps a Pinyin [MatchResult] to a 0..100 integer score for [app.lawnchair.search.algorithms.SearchUtils.fuzzySearch],
     * kept below literal `WeightedRatio` scores so literal apps always outrank Pinyin matches.
     */
    fun toLegacyFuzzyScore(result: MatchResult): Int = when (result.type) {
        MatchType.EXACT_MATCH -> 90
        MatchType.DIRECT_PREFIX -> 86
        MatchType.INITIALS -> if (result.score >= 0.875f) 82 else 80
        MatchType.SUBSTRING -> if (result.score >= 0.71f) 70 else 68
        else -> 0
    }

    private fun parseQuery(rawQuery: String): CompactQuery? {
        val normalized = normalizeText(rawQuery.trim()).lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return null
        val sb = StringBuilder(normalized.length)
        var mask = 0L
        for (i in normalized.indices) {
            val rawChar = normalized[i]
            // Fold Turkish dotless 'ı' produced if a caller lowercased 'I' under tr_TR/az_AZ
            val c = if (rawChar == '\u0131') 'i' else rawChar
            if (PinyinDict.isCjk(c)) {
                sb.append(c)
            } else if (c.isLetterOrDigit()) {
                sb.append(c)
                mask = mask or asciiBit(c)
            }
        }
        if (sb.isEmpty() || sb.length > MAX_QUERY_LEN) return null
        val compact = sb.toString()
        return CompactQuery(
            compact = compact,
            firstCharBit = asciiBit(compact[0]),
            asciiMask = mask,
        )
    }

    private fun getKey(text: String): PinyinKey {
        keyCache[text]?.let { return it }
        val built = buildKey(text)
        if (keyCache.size >= MAX_KEY_CACHE) {
            keyCache.clear()
        }
        keyCache[text] = built
        return built
    }

    private fun buildKey(rawText: String): PinyinKey {
        val text = normalizeText(rawText)
        val units = ArrayList<Unit>(text.length)
        var nextWordStart = true
        var prevWasCjk = false
        var firstMask = 0L
        var allMask = 0L

        for (i in text.indices) {
            val c = text[i]
            val readings = PinyinDict.getPinyins(c)
            if (readings != null) {
                units.add(Unit(orig = c, readings = readings, isWordStart = true))
                for (r in readings) {
                    firstMask = firstMask or asciiBit(r[0])
                    for (k in r.indices) {
                        allMask = allMask or asciiBit(r[k])
                    }
                }
                nextWordStart = true
                prevWasCjk = true
            } else if (c.isLetterOrDigit()) {
                val lc = c.lowercaseChar()
                val wordStart = nextWordStart || prevWasCjk || c.isUpperCase()
                units.add(Unit(orig = lc, readings = null, isWordStart = wordStart))
                val bit = asciiBit(lc)
                allMask = allMask or bit
                if (wordStart || units.size == 1) {
                    firstMask = firstMask or bit
                }
                nextWordStart = false
                prevWasCjk = false
            } else {
                nextWordStart = true
                prevWasCjk = false
            }
        }

        return PinyinKey(
            units = units.toTypedArray(),
            firstCharMask = firstMask,
            allCharMask = allMask,
        )
    }

    /**
     * NFKD-normalizes non-ASCII input and strips combining marks so fullwidth Latin (`ＱＱ`),
     * accented letters (`Café`, tone-marked `wēixìn`), and CJK Compatibility Ideographs
     * (`U+F900..U+FAFF`) normalize consistently across all search paths.
     */
    private fun normalizeText(input: String): String {
        var needsNormalize = false
        for (i in input.indices) {
            if (input[i].code > 0x7F) {
                needsNormalize = true
                break
            }
        }
        if (!needsNormalize) return input

        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFKD)
        val sb = StringBuilder(decomposed.length)
        for (i in decomposed.indices) {
            val ch = decomposed[i]
            if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun matchUnits(query: String, units: Array<Unit>): Int {
        val n = units.size
        val m = query.length
        if (n == 0 || m == 0 || n > MAX_UNITS || m > MAX_QUERY_LEN) return NO_SCORE

        var visited: ByteArray? = null
        var bestScore = NO_SCORE
        val q0 = query[0]

        for (start in 0 until n) {
            if (bestScore == SCORE_EXACT_FULL) break
            if (start > 0 && bestScore != NO_SCORE && bestScore <= SCORE_MID_FULL) break
            if (start > 0 && !units[start].isCjk && !units[start].isWordStart) continue
            if (!canStartAt(units[start], q0)) continue

            val buf = visited ?: ByteArray(n * m).also { visited = it }
            buf.fill(0)
            val s = dfs(
                units = units,
                query = query,
                start = start,
                unitIndex = start,
                queryPos = 0,
                allFull = true,
                hadFull = false,
                matchedCjk = false,
                visited = buf,
            )
            if (s != NO_SCORE && (bestScore == NO_SCORE || s < bestScore)) {
                bestScore = s
            }
        }
        return bestScore
    }

    private fun canStartAt(unit: Unit, qc: Char): Boolean {
        if (unit.orig == qc) return true
        val readings = unit.readings ?: return false
        for (r in readings) {
            if (r[0] == qc) return true
        }
        return false
    }

    private fun dfs(
        units: Array<Unit>,
        query: String,
        start: Int,
        unitIndex: Int,
        queryPos: Int,
        allFull: Boolean,
        hadFull: Boolean,
        matchedCjk: Boolean,
        visited: ByteArray,
    ): Int {
        val n = units.size
        val m = query.length
        if (queryPos == m) {
            if (!matchedCjk) return NO_SCORE
            val coveredAll = unitIndex == n
            return if (start == 0) {
                when {
                    coveredAll && allFull -> SCORE_EXACT_FULL
                    hadFull -> SCORE_PREFIX_FULL
                    coveredAll -> SCORE_INITIALS_COMPLETE
                    else -> SCORE_INITIALS_PREFIX
                }
            } else {
                if (allFull) SCORE_MID_FULL else SCORE_MID_INITIALS
            }
        }
        if (unitIndex >= n) return NO_SCORE

        val stateBit = 1 shl ((if (allFull) 4 else 0) or (if (hadFull) 2 else 0) or (if (matchedCjk) 1 else 0))
        val cell = unitIndex * m + queryPos
        if ((visited[cell].toInt() and stateBit) != 0) return NO_SCORE
        visited[cell] = (visited[cell].toInt() or stateBit).toByte()

        val u = units[unitIndex]
        val qc = query[queryPos]
        var best = NO_SCORE

        fun consider(score: Int) {
            if (score != NO_SCORE && (best == NO_SCORE || score < best)) {
                best = score
            }
        }

        val readings = u.readings
        if (readings != null) {
            // Direct Hanzi match (supports mixed CJK + Pinyin such as "微信jt")
            if (qc == u.orig) {
                consider(
                    dfs(units, query, start, unitIndex + 1, queryPos + 1, allFull, true, true, visited),
                )
            }

            for (r in readings) {
                if (r[0] != qc) continue
                val rLen = r.length
                val limit = minOf(rLen, m - queryPos)
                var common = 1
                while (common < limit && r[common] == query[queryPos + common]) {
                    common++
                }

                // Full syllable match (keep 1-letter syllables like a/e/o out of DIRECT_PREFIX
                // promotion unless they cover the entire title, so "a"/"e"/"elm" stay INITIALS)
                if (common == rLen) {
                    consider(
                        dfs(
                            units = units,
                            query = query,
                            start = start,
                            unitIndex = unitIndex + 1,
                            queryPos = queryPos + rLen,
                            allFull = allFull,
                            hadFull = hadFull || rLen >= 2,
                            matchedCjk = true,
                            visited = visited,
                        ),
                    )
                }

                // Query terminates on a prefix of this syllable (e.g. "weix", "zhaosh", "wx")
                if (queryPos + common == m && common < rLen) {
                    val multiNonDigraph = common >= 2 && !(common == 2 && isDigraph(r))
                    consider(
                        dfs(units, query, start, unitIndex + 1, m, false, hadFull || multiNonDigraph, true, visited),
                    )
                }

                // Single-letter initial (e.g. "wx", "wxin", "zgyh")
                if (queryPos + 1 < m && rLen > 1) {
                    consider(
                        dfs(units, query, start, unitIndex + 1, queryPos + 1, false, hadFull, true, visited),
                    )
                }

                // Digraph initial zh/ch/sh (e.g. "zhshyh", "chq", "shzh")
                if (common >= 2 && queryPos + 2 < m && rLen > 2 && isDigraph(r)) {
                    consider(
                        dfs(units, query, start, unitIndex + 1, queryPos + 2, false, hadFull, true, visited),
                    )
                }
            }
        } else if (qc == u.orig) {
            // Non-CJK literal character (e.g. "qqyy" -> "QQ音乐")
            consider(
                dfs(units, query, start, unitIndex + 1, queryPos + 1, allFull, hadFull, matchedCjk, visited),
            )
        }

        return best
    }

    private fun isDigraph(syllable: String): Boolean {
        if (syllable.length < 2 || syllable[1] != 'h') return false
        val c0 = syllable[0]
        return c0 == 'z' || c0 == 'c' || c0 == 's'
    }

    private fun asciiBit(c: Char): Long = when (c) {
        in 'a'..'z' -> 1L shl (c - 'a')
        in '0'..'9' -> 1L shl (26 + (c - '0'))
        else -> 0L
    }
}

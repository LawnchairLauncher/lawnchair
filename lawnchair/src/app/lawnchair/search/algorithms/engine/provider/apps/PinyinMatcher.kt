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
        val orig: Int,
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
        val compact: IntArray,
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
     * Returns `true` only when [query] matches every character of [appName] in full from start to
     * end (full Pinyin, literal Hanzi, or mixed full-syllable CJK+Pinyin). Rejects partial
     * prefixes, initials, untrimmed whitespace, and titles whose trailing/unsupported letters are
     * missing from [query].
     */
    fun isExactMatch(appName: String, query: String): Boolean {
        if (query.isEmpty() || query.trim() != query) return false
        return match(appName, query).type == MatchType.EXACT_MATCH
    }

    /**
     * Merges native fuzzywuzzy matches with Mandarin Pinyin matches for
     * [app.lawnchair.search.algorithms.SearchUtils.fuzzySearch], preserving the exact relative
     * order of native matches while ensuring Pinyin matches never outrank literal exact/prefix
     * matches regardless of raw fuzzywuzzy score deltas.
     */
    fun <T> mergeLegacyFuzzyMatches(
        queryLower: String,
        nativeMatches: List<Pair<T, Int>>,
        candidates: List<T>,
        maxResultsCount: Int,
        locale: Locale = Locale.getDefault(),
        titleOf: (T) -> String?,
    ): List<T> {
        if (maxResultsCount <= 0) return emptyList()

        val pinyinScores = LinkedHashMap<T, Int>()
        for (item in candidates) {
            val title = titleOf(item) ?: continue
            val result = match(title, queryLower)
            if (result.type != MatchType.NO_MATCH) {
                pinyinScores[item] = toLegacyFuzzyScore(result)
            }
        }

        if (pinyinScores.isEmpty()) {
            return nativeMatches.take(maxResultsCount).map { it.first }
        }

        fun isLiteralPrefix(item: T): Boolean {
            if (queryLower.isEmpty()) return false
            val lower = titleOf(item)?.lowercase(locale) ?: return false
            return lower == queryLower || lower.startsWith(queryLower)
        }

        // Keep native matches in their exact native order unless a non-prefix CJK item scored
        // strictly higher via Pinyin (in which case it moves to the Pinyin stream).
        val nativeStream = ArrayList<Pair<T, Int>>(nativeMatches.size)
        val nativeSeen = HashSet<T>(nativeMatches.size * 2)
        var lastLiteralPrefixIdx = -1
        for (pair in nativeMatches) {
            val (item, nativeScore) = pair
            val literalPrefix = isLiteralPrefix(item)
            val pinyinScore = pinyinScores[item]
            if (literalPrefix || pinyinScore == null || nativeScore >= pinyinScore) {
                nativeStream.add(pair)
                nativeSeen.add(item)
                if (literalPrefix) {
                    lastLiteralPrefixIdx = nativeStream.lastIndex
                }
            }
        }

        val pinyinStream = pinyinScores.entries
            .filter { it.key !in nativeSeen }
            .sortedByDescending { it.value }

        val merged = ArrayList<T>(minOf(maxResultsCount, nativeStream.size + pinyinStream.size))
        var ni = 0
        var pi = 0
        while (merged.size < maxResultsCount && (ni < nativeStream.size || pi < pinyinStream.size)) {
            val takeNative = when {
                pi >= pinyinStream.size -> true
                ni >= nativeStream.size -> false
                ni <= lastLiteralPrefixIdx -> true
                else -> nativeStream[ni].second >= pinyinStream[pi].value
            }
            if (takeNative) {
                merged.add(nativeStream[ni++].first)
            } else {
                merged.add(pinyinStream[pi++].key)
            }
        }
        return merged
    }

    internal fun toLegacyFuzzyScore(result: MatchResult): Int = when (result.type) {
        MatchType.EXACT_MATCH -> 90
        MatchType.DIRECT_PREFIX -> 86
        MatchType.INITIALS -> if (result.score >= 0.875f) 82 else 80
        MatchType.SUBSTRING -> if (result.score >= 0.71f) 70 else 68
        else -> 0
    }

    private fun parseQuery(rawQuery: String): CompactQuery? {
        val normalized = normalizeText(rawQuery.trim())
        if (normalized.isEmpty()) return null

        val codePoints = IntArray(normalized.length)
        var count = 0
        var mask = 0L
        var i = 0
        while (i < normalized.length) {
            val cp = normalized.codePointAt(i)
            i += Character.charCount(cp)
            if (cp <= 0xFFFF && PinyinDict.isCjk(cp.toChar())) {
                if (count >= MAX_QUERY_LEN) return null
                codePoints[count++] = cp
            } else if (Character.isLetterOrDigit(cp)) {
                if (count >= MAX_QUERY_LEN) return null
                // Fold Turkish dotless 'ı' produced if a caller lowercased 'I' under tr_TR/az_AZ
                val lowerCp = if (cp == '\u0131'.code) 'i'.code else Character.toLowerCase(cp)
                codePoints[count++] = lowerCp
                mask = mask or asciiBit(lowerCp)
            }
        }
        if (count == 0) return null
        val compact = codePoints.copyOf(count)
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

        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val readings = if (cp <= 0xFFFF) PinyinDict.getPinyins(cp.toChar()) else null
            if (readings != null) {
                units.add(Unit(orig = cp, readings = readings, isWordStart = true))
                for (r in readings) {
                    firstMask = firstMask or asciiBit(r[0].code)
                    for (k in r.indices) {
                        allMask = allMask or asciiBit(r[k].code)
                    }
                }
                nextWordStart = true
                prevWasCjk = true
            } else if (Character.isLetterOrDigit(cp)) {
                // Preserves BMP and supplementary-plane letters (e.g. CJK Ext-B '𠮷') as barriers
                val lowerCp = Character.toLowerCase(cp)
                val wordStart = nextWordStart || prevWasCjk || Character.isUpperCase(cp)
                units.add(Unit(orig = lowerCp, readings = null, isWordStart = wordStart))
                val bit = asciiBit(lowerCp)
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
        var i = 0
        while (i < decomposed.length) {
            val cp = decomposed.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (Character.getType(cp) != Character.NON_SPACING_MARK.toInt()) {
                sb.appendCodePoint(cp)
            }
            i += charCount
        }
        return sb.toString()
    }

    private fun matchUnits(query: IntArray, units: Array<Unit>): Int {
        val n = units.size
        val m = query.size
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

    private fun canStartAt(unit: Unit, qcp: Int): Boolean {
        if (unit.orig == qcp) return true
        val readings = unit.readings ?: return false
        for (r in readings) {
            if (r[0].code == qcp) return true
        }
        return false
    }

    private fun dfs(
        units: Array<Unit>,
        query: IntArray,
        start: Int,
        unitIndex: Int,
        queryPos: Int,
        allFull: Boolean,
        hadFull: Boolean,
        matchedCjk: Boolean,
        visited: ByteArray,
    ): Int {
        val n = units.size
        val m = query.size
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
        val qcp = query[queryPos]
        var best = NO_SCORE

        fun consider(score: Int) {
            if (score != NO_SCORE && (best == NO_SCORE || score < best)) {
                best = score
            }
        }

        val readings = u.readings
        if (readings != null) {
            // Direct Hanzi match (supports mixed CJK + Pinyin such as "微xin", "微信jt")
            if (qcp == u.orig) {
                consider(
                    dfs(units, query, start, unitIndex + 1, queryPos + 1, allFull, true, true, visited),
                )
            }

            for (r in readings) {
                if (r[0].code != qcp) continue
                val rLen = r.length
                val limit = minOf(rLen, m - queryPos)
                var common = 1
                while (common < limit && r[common].code == query[queryPos + common]) {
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
        } else if (qcp == u.orig) {
            // Non-CJK literal code point (e.g. "qqyy" -> "QQ音乐", "weixin𠮷" -> "微信𠮷")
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

    private fun asciiBit(cp: Int): Long = when (cp) {
        in 'a'.code..'z'.code -> 1L shl (cp - 'a'.code)
        in '0'.code..'9'.code -> 1L shl (26 + (cp - '0'.code))
        else -> 0L
    }
}

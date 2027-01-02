/*
 * Copyright 2026, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package app.lawnchair.search.algorithms.engine.provider.apps

import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class PinyinMatcherTest {

    @Test
    fun fullPinyin_matchesAsExactMatch() {
        assertThat(PinyinMatcher.match("微信", "weixin").type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("支付宝", "zhifubao").type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("知乎", "zhihu").type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("网易云音乐", "wangyiyunyinyue").type)
            .isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("饿了么", "eleme").type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("〇", "ling").type).isEqualTo(MatchType.EXACT_MATCH)
    }

    @Test
    fun initialsAndDigraphs_matchAtInitialsTier() {
        assertThat(PinyinMatcher.match("微信", "wx").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("支付宝", "zfb").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("中国银行", "zgyh").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("网易云音乐", "wyyyy").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("招商银行", "zhshyh").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("重庆", "chq").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("深圳", "shzh").type).isEqualTo(MatchType.INITIALS)
        // Single-letter syllables (a/e/o) must stay INITIALS, not DIRECT_PREFIX
        assertThat(PinyinMatcher.match("阿里巴巴", "a").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("阿里巴巴", "al").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("饿了么", "e").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("饿了么", "elm").type).isEqualTo(MatchType.INITIALS)
    }

    @Test
    fun prefixesAndSpacedQueries_matchProperly() {
        assertThat(PinyinMatcher.match("微信", "weix").type).isEqualTo(MatchType.DIRECT_PREFIX)
        assertThat(PinyinMatcher.match("微信", "wxin").type).isEqualTo(MatchType.DIRECT_PREFIX)
        assertThat(PinyinMatcher.match("招商银行", "zhaosh").type).isEqualTo(MatchType.DIRECT_PREFIX)
        assertThat(PinyinMatcher.match("招商银行", "zsyinhang").type)
            .isEqualTo(MatchType.DIRECT_PREFIX)
        assertThat(PinyinMatcher.match("微信", "wei xin").type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("中国银行", "zg yh").type).isEqualTo(MatchType.INITIALS)
    }

    @Test
    fun polyphonesAndUmlautAliases_matchAllCommonReadings() {
        assertThat(PinyinMatcher.match("中国银行", "zhongguoyinhang").type)
            .isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("中国银行", "zgyh").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("旅行", "lvxing").type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("旅行", "luxing").type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("绿洲", "lvzhou").type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("绿洲", "luzhou").type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("重庆", "chongqing").type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("重庆", "cq").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("长沙", "changsha").type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("长沙", "cs").type).isEqualTo(MatchType.INITIALS)
    }

    @Test
    fun mixedCjkPunctuationAndNormalization_matchConsistently() {
        assertThat(PinyinMatcher.match("QQ音乐", "qqyy").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("QQ音乐", "qqyinyue").type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("QQ音乐", "yinyue").type).isEqualTo(MatchType.SUBSTRING)
        assertThat(PinyinMatcher.match("QQ音乐", "yy").type).isEqualTo(MatchType.SUBSTRING)
        assertThat(PinyinMatcher.match("微信截图", "微信jt").type).isEqualTo(MatchType.DIRECT_PREFIX)
        // Pure Latin prefix of a mixed title must be left to native matching
        assertThat(PinyinMatcher.match("QQ音乐", "qq").type).isEqualTo(MatchType.NO_MATCH)

        // Punctuated titles, fullwidth Latin, accented Latin+CJK, tone-marked Pinyin, CJK compat
        assertThat(PinyinMatcher.match("美团-外卖", "meituan-waimai").type)
            .isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("美团-外卖", "mtwm").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("微信·读书", "weixin·dushu").type)
            .isEqualTo(MatchType.EXACT_MATCH)
        assertThat(PinyinMatcher.match("ＱＱ音乐", "qqyy").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("Café微信", "cafewx").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("Café微信", "caféwx").type).isEqualTo(MatchType.INITIALS)
        assertThat(PinyinMatcher.match("微信", "wēixìn").type).isEqualTo(MatchType.EXACT_MATCH)
        // U+FA1B (福) NFKD-normalizes to U+798F (福)
        assertThat(PinyinMatcher.match("\uFA1B音", "fuyin").type).isEqualTo(MatchType.EXACT_MATCH)
    }

    @Test
    fun turkishLocale_uppercaseAndDotlessI_stillMatchPinyin() {
        val original = Locale.getDefault()
        try {
            val turkish = Locale.forLanguageTag("tr-TR")
            Locale.setDefault(turkish)
            assertThat(PinyinMatcher.match("微信", "WEIXIN").type).isEqualTo(MatchType.EXACT_MATCH)
            assertThat(PinyinMatcher.match("知乎", "ZHIHU".lowercase(turkish)).type)
                .isEqualTo(MatchType.EXACT_MATCH)
            assertThat(PinyinMatcher.isExactMatch("知乎", "ZHIHU".lowercase(turkish))).isTrue()
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun nonCjkAndUnrelatedQueries_doNotMatch() {
        assertThat(PinyinDict.hasCjk("Google Maps")).isFalse()
        assertThat(PinyinMatcher.match("Google Maps", "gm").type).isEqualTo(MatchType.NO_MATCH)
        assertThat(PinyinMatcher.match("淘宝", "wx").type).isEqualTo(MatchType.NO_MATCH)
        assertThat(PinyinMatcher.match("微信", "").type).isEqualTo(MatchType.NO_MATCH)
        assertThat(PinyinMatcher.match("微信", "   ").type).isEqualTo(MatchType.NO_MATCH)
        assertThat(PinyinMatcher.match("微信", "---").type).isEqualTo(MatchType.NO_MATCH)
        assertThat(PinyinMatcher.match("微信", "weixinz").type).isEqualTo(MatchType.NO_MATCH)
    }

    @Test
    fun hiddenAppExactMatch_onlyRevealsCompleteFullPinyin() {
        assertThat(PinyinMatcher.isExactMatch("微信", "weixin")).isTrue()
        assertThat(PinyinMatcher.isExactMatch("微信", "微xin")).isTrue()
        assertThat(PinyinMatcher.isExactMatch("QQ音乐", "qqyinyue")).isTrue()
        assertThat(PinyinMatcher.isExactMatch("美团-外卖", "meituan-waimai")).isTrue()
        assertThat(PinyinMatcher.isExactMatch("微信", "微x")).isFalse()
        assertThat(PinyinMatcher.isExactMatch("微信", " weixin ")).isFalse()
        assertThat(PinyinMatcher.isExactMatch("微信", "weix")).isFalse()
        assertThat(PinyinMatcher.isExactMatch("微信", "wx")).isFalse()
        assertThat(PinyinMatcher.isExactMatch("中国银行", "yinhang")).isFalse()
        // Supplementary-plane letters (CJK Ext-B U+20BB7 '𠮷') must not be discarded
        val extBTitle = "微信\uD842\uDFB7"
        assertThat(PinyinMatcher.isExactMatch(extBTitle, "weixin")).isFalse()
        assertThat(PinyinMatcher.isExactMatch(extBTitle, "weixin\uD842\uDFB7")).isTrue()
        assertThat(PinyinMatcher.match(extBTitle, "wx").type).isEqualTo(MatchType.INITIALS)
    }

    @Test
    fun legacyFuzzyMerge_preservesLiteralPrefixPriorityOverHigherPinyinScore() {
        // Simulates fuzzywuzzy 1.4.0 WeightedRatio("weixi", "WWeixin") == 83 vs Pinyin prefix 86
        val apps = listOf("微信", "Weixin", "Wexi")
        val nativeMatches = listOf("Weixin" to 83, "Wexi" to 80)

        val top1 = PinyinMatcher.mergeLegacyFuzzyMatches(
            queryLower = "weixi",
            nativeMatches = nativeMatches,
            candidates = apps,
            maxResultsCount = 1,
            titleOf = { it },
        )
        assertThat(top1).isEqualTo(listOf("Weixin"))

        val top3 = PinyinMatcher.mergeLegacyFuzzyMatches(
            queryLower = "weixi",
            nativeMatches = nativeMatches,
            candidates = apps,
            maxResultsCount = 3,
            titleOf = { it },
        )
        assertThat(top3).isEqualTo(listOf("Weixin", "微信", "Wexi"))

        // Pinyin exact match still beats weak non-prefix fuzzy noise
        val zhihuTop = PinyinMatcher.mergeLegacyFuzzyMatches(
            queryLower = "zhihu",
            nativeMatches = listOf("Zhui" to 68),
            candidates = listOf("Zhui", "知乎"),
            maxResultsCount = 2,
            titleOf = { it },
        )
        assertThat(zhihuTop).isEqualTo(listOf("知乎", "Zhui"))

        // Adding a Pinyin match must not reorder native non-CJK matches
        val nativeLatinOrder = listOf("My Weixi" to 84, "Weixin" to 83)
        val withoutPinyin = PinyinMatcher.mergeLegacyFuzzyMatches(
            queryLower = "weixi",
            nativeMatches = nativeLatinOrder,
            candidates = listOf("My Weixi", "Weixin"),
            maxResultsCount = 3,
            titleOf = { it },
        )
        val withPinyin = PinyinMatcher.mergeLegacyFuzzyMatches(
            queryLower = "weixi",
            nativeMatches = nativeLatinOrder,
            candidates = listOf("My Weixi", "Weixin", "微信"),
            maxResultsCount = 3,
            titleOf = { it },
        )
        assertThat(withoutPinyin).isEqualTo(listOf("My Weixi", "Weixin"))
        assertThat(withPinyin).isEqualTo(listOf("My Weixi", "Weixin", "微信"))

        // Literal Hanzi/mixed match must stay ahead of Pinyin-only match even if nativeScore < pinyinScore
        val mixedTop1 = PinyinMatcher.mergeLegacyFuzzyMatches(
            queryLower = "微xin",
            nativeMatches = listOf("微xin" to 89),
            candidates = listOf("微信", "微xin"),
            maxResultsCount = 1,
            titleOf = { it },
        )
        assertThat(mixedTop1).isEqualTo(listOf("微xin"))
        val mixedTop2 = PinyinMatcher.mergeLegacyFuzzyMatches(
            queryLower = "微xin",
            nativeMatches = listOf("微xin" to 89),
            candidates = listOf("微信", "微xin"),
            maxResultsCount = 2,
            titleOf = { it },
        )
        assertThat(mixedTop2).isEqualTo(listOf("微xin", "微信"))
    }

    @Test
    fun appMatcher_preservesLiteralPriorityOverPinyinInEveryTier() {
        val literalExact = AppMatcher.match("weixin", "weixin")
        val pinyinExact = AppMatcher.match("微信", "weixin")
        assertThat(literalExact.type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(pinyinExact.type).isEqualTo(MatchType.EXACT_MATCH)
        assertThat(literalExact.score).isGreaterThan(pinyinExact.score)

        val literalPrefix = AppMatcher.match("Weather Forecast", "we")
        val pinyinPrefix = AppMatcher.match("微信", "we")
        assertThat(literalPrefix.type).isEqualTo(MatchType.DIRECT_PREFIX)
        assertThat(pinyinPrefix.type).isEqualTo(MatchType.DIRECT_PREFIX)
        assertThat(literalPrefix.score).isGreaterThan(pinyinPrefix.score)

        val literalInitials = AppMatcher.match("World Clock", "wc")
        val pinyinInitials = AppMatcher.match("微查", "wc")
        assertThat(literalInitials.type).isEqualTo(MatchType.INITIALS)
        assertThat(pinyinInitials.type).isEqualTo(MatchType.INITIALS)
        assertThat(literalInitials.score).isGreaterThan(pinyinInitials.score)

        val literalAmazon = AppMatcher.match("Amazon Shopping", "a")
        val pinyinAli = AppMatcher.match("阿里巴巴", "a")
        assertThat(literalAmazon.type.priority).isLessThan(pinyinAli.type.priority)

        val literalElement = AppMatcher.match("Element", "e")
        val pinyinEleme = AppMatcher.match("饿了么", "e")
        assertThat(literalElement.type.priority).isLessThan(pinyinEleme.type.priority)

        assertThat(AppMatcher.match("中国银行", "zgyh").type).isEqualTo(MatchType.INITIALS)
        assertThat(AppMatcher.match("Google Maps", "gm").type).isEqualTo(MatchType.INITIALS)
    }
}

/*
 * Copyright 2026, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package app.lawnchair.search.algorithms

import android.content.ComponentName
import android.content.Intent
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import app.lawnchair.ui.preferences.components.HiddenAppsInSearch
import com.android.launcher3.model.data.AppInfo
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class SearchUtilsTest {

    private fun fakeApp(
        pkg: String,
        title: String,
        sectionName: String,
    ): AppInfo = AppInfo(
        ComponentName(pkg, "$pkg.MainActivity"),
        title,
        Process.myUserHandle(),
        Intent(),
    ).apply {
        this.sectionName = sectionName
    }

    @Test
    fun fuzzySearch_preservesLiteralPrefixPriorityOverHigherPinyinScore() {
        val apps = listOf(
            fakeApp("com.tencent.mm", "微信", "W"),
            fakeApp("com.example.weixin", "Weixin", "W"),
            fakeApp("com.example.wexi", "Wexi", "W"),
        )

        val top1 = SearchUtils.fuzzySearch(
            apps = apps,
            query = "weixi",
            maxResultsCount = 1,
            hiddenApps = emptySet(),
            hiddenAppsInSearch = HiddenAppsInSearch.NEVER,
        )
        assertThat(top1.map { it.title?.toString() }).isEqualTo(listOf("Weixin"))

        val top3 = SearchUtils.fuzzySearch(
            apps = apps,
            query = "weixi",
            maxResultsCount = 3,
            hiddenApps = emptySet(),
            hiddenAppsInSearch = HiddenAppsInSearch.NEVER,
        )
        assertThat(top3.map { it.title?.toString() }).isEqualTo(listOf("Weixin", "微信", "Wexi"))
    }

    @Test
    fun fuzzySearch_doesNotReorderNonCjkMatchesWhenPinyinMatches() {
        val myWeixi = fakeApp("com.example.myweixi", "My Weixi", "M")
        val weixin = fakeApp("com.example.weixin", "Weixin", "W")
        val wechat = fakeApp("com.tencent.mm", "微信", "W")

        val withoutCjk = SearchUtils.fuzzySearch(
            apps = listOf(myWeixi, weixin),
            query = "weixi",
            maxResultsCount = 3,
            hiddenApps = emptySet(),
            hiddenAppsInSearch = HiddenAppsInSearch.NEVER,
        ).map { it.title?.toString() }

        val withCjk = SearchUtils.fuzzySearch(
            apps = listOf(myWeixi, weixin, wechat),
            query = "weixi",
            maxResultsCount = 3,
            hiddenApps = emptySet(),
            hiddenAppsInSearch = HiddenAppsInSearch.NEVER,
        ).map { it.title?.toString() }

        assertThat(withoutCjk).isEqualTo(listOf("My Weixi", "Weixin"))
        assertThat(withCjk).isEqualTo(listOf("My Weixi", "Weixin", "微信"))
    }

    @Test
    fun fuzzySearch_keepsLiteralMixedHanziMatchAheadOfPinyinTie() {
        val apps = listOf(
            fakeApp("com.tencent.mm", "微信", "W"),
            fakeApp("com.example.mixed", "微xin", "W"),
        )

        val top1 = SearchUtils.fuzzySearch(
            apps = apps,
            query = "微xin",
            maxResultsCount = 1,
            hiddenApps = emptySet(),
            hiddenAppsInSearch = HiddenAppsInSearch.NEVER,
        )
        assertThat(top1.map { it.title?.toString() }).isEqualTo(listOf("微xin"))

        val top2 = SearchUtils.fuzzySearch(
            apps = apps,
            query = "微xin",
            maxResultsCount = 2,
            hiddenApps = emptySet(),
            hiddenAppsInSearch = HiddenAppsInSearch.NEVER,
        )
        assertThat(top2.map { it.title?.toString() }).isEqualTo(listOf("微xin", "微信"))
    }
}

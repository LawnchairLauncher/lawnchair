package app.lawnchair.util

import android.annotation.SuppressLint
import android.os.Build
import android.util.Log
import com.android.launcher3.Utilities

private const val TAG = "Compatibility"

val isOnePlusStock = checkOnePlusStock()

val isGestureNavContractCompatible = checkGestureNavContract()

val isNothingOs = checkNothingStock()

/** Generic check to identify if the device is using Android 17 Initial build.
 *
 * (excluding Developer Preview/Beta/Milestone Stability build)
 *
 * Note: This MUST be in sync with [isAndroidCinnamonbunInitial] in [com.android.wm.shell.shared.split.SplitBounds] */
val isAndroidCinnamonbunInitial = checkGenericCinnamonbunInitial()

/** Generic check to identify if the device is using Android 16 QPR3 build.
 *
 * (excluding Developer Preview/Beta/Milestone Stability build)
 *
 * Note: This MUST be in sync with [isAndroidBaklavaThirdQuarterlyRelease] in [com.android.wm.shell.shared.split.SplitBounds] */
val isAndroidBaklavaThirdQuarterlyRelease = checkGenericBaklavaThirdQuarterlyRelease()

/** Generic check to identify if the device is using Android 16 QPR2 build.
 *
 * (excluding Developer Preview/Beta/Milestone Stability build)
 *
 * Note: This MUST be in sync with [isAndroidBaklavaSecondQuarterlyRelease] in [com.android.wm.shell.shared.split.SplitBounds] */
val isAndroidBaklavaSecondQuarterlyRelease = checkGenericBaklavaSecondQuarterlyRelease()

/** Generic check to identify if the device is using Android 16 QPR1 build.
 *
 * (excluding Developer Preview/Beta/Milestone Stability build)
 *
 * Note: This MUST be in sync with [isAndroidBaklavaFirstQuarterlyRelease] in [com.android.wm.shell.shared.split.SplitBounds] */
val isAndroidBaklavaFirstQuarterlyRelease = checkGenericBaklavaFirstQuarterlyRelease()

/** Generic check to identify if the device is using Android 16 Initial build.
 *
 * (excluding Developer Preview/Beta/Milestone Stability build) */
val isAndroidBaklavaInitial = checkGenericBaklavaInitial()

/** Generic check to identify if the device is using Android 15 QPR1 build.
 *
 * (excluding Developer Preview/Beta/Milestone Stability build) */
val isAndroidVFirstQuarterlyRelease = checkGenericVFirstQuarterlyRelease()

/** Generic check to identify if the device is using Android 15 Initial build.
 *
 * (excluding Developer Preview/Beta/Milestone Stability build) */
val isAndroidVInitial = checkGenericVInitial()

private fun checkOnePlusStock(): Boolean = when {
    getSystemProperty("ro.rom.version", "")
        .contains(Regex("Oxygen OS|Hydrogen OS|O2_BETA|H2_BETA")) -> true

    getSystemProperty("ro.oxygen.version", "").isNotEmpty() -> true

    getSystemProperty("ro.hydrogen.version", "").isNotEmpty() -> true

    else -> false
}

private fun checkSamsungStock(): Boolean = when {
    getSystemProperty("ro.build.version.oneui", "").isNotEmpty() -> true
    getSystemProperty("ro.build.PDA", "").isNotEmpty() && getSystemProperty("ro.build.hidden_ver", "").isNotEmpty() -> true
    else -> false
}

private fun checkXiaomiStock(): Boolean = when {
    getSystemProperty("ro.miui.ui.version.name", "").isNotEmpty() -> true
    getSystemProperty("ro.miui.ui.version.code", "").isNotEmpty() -> true
    else -> false
}

private fun checkHuaweiHonorStock(): Boolean = when {
    getSystemProperty("ro.build.hw_emui_api_level", "").isNotEmpty() -> true
    getSystemProperty("ro.config.huawei_smallwindow", "").isNotEmpty() -> true
    else -> false
}

private fun checkOppoStock(): Boolean = when {
    getSystemProperty("ro.oppo.version", "").isNotEmpty() -> true
    getSystemProperty("ro.build.version.opporom", "").isNotEmpty() -> true
    else -> false
}

private fun checkMeizuStock(): Boolean = when {
    getSystemProperty("ro.meizu.build.number", "").isNotEmpty() -> true
    getSystemProperty("ro.meizu.project.id", "").isNotEmpty() -> true
    else -> false
}

private fun checkNothingStock(): Boolean = when {
    getSystemProperty("ro.nothing.version.id", "").isNotEmpty() -> true
    getSystemProperty("ro.build.nothing.version", "").isNotEmpty() -> true
    getSystemProperty("ro.build.nothing.feature.base", "").isNotEmpty() -> true
    else -> false
}

private fun checkGenericCinnamonbunInitial(): Boolean = Utilities.ATLEAST_CINNAMON_BUN

private fun checkGenericBaklavaFirstQuarterlyRelease(): Boolean = when {
    Utilities.ATLEAST_BAKLAVA && arrayOf("BP3A.", "BD3A.").any { prefix -> Build.FINGERPRINT.contains(prefix) } -> true
    else -> false
}

private fun checkGenericBaklavaSecondQuarterlyRelease(): Boolean = Utilities.ATLEAST_BAKLAVA_1

private fun checkGenericBaklavaThirdQuarterlyRelease(): Boolean = when {
    Utilities.ATLEAST_BAKLAVA_1 && Build.FINGERPRINT.contains("CP1A.") -> true
    else -> false
}

private fun checkGenericBaklavaInitial(): Boolean = when {
    arrayOf("BP2A.", "BD1A.").any { prefix -> Build.FINGERPRINT.contains(prefix) } -> true
    else -> false
}

private fun checkGenericVInitial(): Boolean = when {
    Utilities.ATLEAST_V && Build.FINGERPRINT.contains("AP3A") -> true
    else -> false
}

private fun checkGenericVFirstQuarterlyRelease(): Boolean = when {
    Utilities.ATLEAST_V && Build.FINGERPRINT.contains("AP4A") -> true
    else -> false
}

fun requiresSeparateNavigationBar(): Boolean = when {
    isAndroidVInitial || isAndroidVFirstQuarterlyRelease -> true

    // HyperOS keeps the navigation bar in SystemUI on this Android 15 build.
    Build.VERSION.SDK_INT == Build.VERSION_CODES.VANILLA_ICE_CREAM && Build.ID == "AQ3A.240912.001" -> checkXiaomiStock()

    else -> false
}

private fun checkGestureNavContract(): Boolean = when {
    !Utilities.ATLEAST_Q -> false
    checkOnePlusStock() -> false
    checkSamsungStock() -> false
    checkXiaomiStock() -> false
    checkHuaweiHonorStock() -> false
    checkOppoStock() -> false
    checkMeizuStock() -> false
    else -> true
}

fun getSystemProperty(property: String, defaultValue: String): String {
    try {
        @SuppressLint("PrivateApi")
        val value = Class.forName("android.os.SystemProperties")
            .getDeclaredMethod("get", String::class.java)
            .apply { isAccessible }
            .invoke(null, property) as String
        if (value.isNotEmpty()) {
            return value
        }
    } catch (_: Exception) {
        Log.d(TAG, "Unable to read system properties")
    }
    return defaultValue
}

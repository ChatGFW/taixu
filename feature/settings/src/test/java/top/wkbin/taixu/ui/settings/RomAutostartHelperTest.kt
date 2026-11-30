package top.wkbin.taixu.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RomAutostartHelperTest {

    @Test
    fun detectRomSeparatesHonorFromHuaweiAndMatchesOems() {
        assertEquals(RomAutostartHelper.RomBrand.HONOR, RomAutostartHelper.detectRom("HONOR", "HONOR", "kirin"))
        assertEquals(RomAutostartHelper.RomBrand.HUAWEI, RomAutostartHelper.detectRom("HUAWEI", "HUAWEI", "kirin"))
        assertEquals(RomAutostartHelper.RomBrand.XIAOMI, RomAutostartHelper.detectRom("Xiaomi", "Redmi", "qcom"))
        assertEquals(RomAutostartHelper.RomBrand.VIVO, RomAutostartHelper.detectRom("vivo", "iQOO", "mtk"))
        assertEquals(RomAutostartHelper.RomBrand.OPPO, RomAutostartHelper.detectRom("OnePlus", "OnePlus", "qcom"))
        assertEquals(RomAutostartHelper.RomBrand.OTHER, RomAutostartHelper.detectRom("Google", "Pixel", "tensor"))
    }

    @Test
    fun buildIntentsIncludesVendorSpecificExtrasForHighPowerAndPopup() {
        val xiaomiPower = RomAutostartHelper.buildIntents(
            packageName = "top.wkbin.taixu",
            appLabel = "太墟",
            brand = RomAutostartHelper.RomBrand.XIAOMI,
            topic = RomAutostartHelper.RomSettingTopic.BACKGROUND_HIGH_POWER,
        )
        assertTrue(xiaomiPower.isNotEmpty())
        assertEquals("com.miui.powerkeeper", xiaomiPower.first().component?.packageName)
        assertEquals("top.wkbin.taixu", xiaomiPower.first().getStringExtra("package_name"))
        assertEquals("太墟", xiaomiPower.first().getStringExtra("package_label"))

        val vivoPopup = RomAutostartHelper.buildIntents(
            packageName = "top.wkbin.taixu",
            appLabel = "太墟",
            brand = RomAutostartHelper.RomBrand.VIVO,
            topic = RomAutostartHelper.RomSettingTopic.BACKGROUND_POPUP,
        )
        assertTrue(vivoPopup.size >= 2)
        assertEquals("top.wkbin.taixu", vivoPopup.first().getStringExtra("packagename"))

        val honorAutostart = RomAutostartHelper.buildIntents(
            packageName = "top.wkbin.taixu",
            appLabel = "太墟",
            brand = RomAutostartHelper.RomBrand.HONOR,
            topic = RomAutostartHelper.RomSettingTopic.AUTOSTART,
        )
        assertEquals("com.hihonor.systemmanager", honorAutostart.first().component?.packageName)
    }
}

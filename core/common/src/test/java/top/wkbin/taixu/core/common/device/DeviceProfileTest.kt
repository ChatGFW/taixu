package top.wkbin.taixu.core.common.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceProfileTest {

    @Test
    fun `resolves Xiaomi HyperOS and MIUI profiles`() {
        val hyper = DeviceProfile.resolve("Xiaomi", "Redmi", "mondrian", "UKQ1", "OS2.0.5") { prop ->
            if (prop == "ro.mi.os.version.name") "OS2.0.5.0.VMNCNXM" else null
        }
        assertEquals(VendorFamily.Xiaomi, hyper.family)
        assertEquals(SystemSkin.HyperOS, hyper.skin)
        assertEquals(2, hyper.skinMajor)
        assertTrue(hyper.needsBackgroundAutoStartHint)
        assertFalse(hyper.wirelessDebuggingLikelyMissing)
        assertTrue(hyper.rom.contains("HyperOS"))

        val miui = DeviceProfile.resolve("Xiaomi", "Xiaomi", "fuxi", "TKQ1", "V14.0.2") { prop ->
            if (prop == "ro.miui.ui.version.name") "V140" else null
        }
        assertEquals(SystemSkin.MIUI, miui.skin)
    }

    @Test
    fun `resolves Oplus, Vivo, Honor, Samsung, Huawei, emulator, and generic`() {
        val realme = DeviceProfile.resolve("OPPO", "realme", "rmx", "UKQ1", "1") { prop ->
            if (prop == "ro.build.version.realmeui") "V5.0" else null
        }
        assertEquals(VendorFamily.Oplus, realme.family)
        assertEquals(SystemSkin.RealmeUI, realme.skin)
        assertEquals(5, realme.skinMajor)

        val oxygen = DeviceProfile.resolve("OnePlus", "OnePlus", "op12", "UKQ1", "1") { prop ->
            if (prop == "ro.oxygen.version") "14.0.1" else null
        }
        assertEquals(SystemSkin.OxygenOS, oxygen.skin)
        assertEquals(14, oxygen.skinMajor)

        val color = DeviceProfile.resolve("OPPO", "OPPO", "findx", "UKQ1", "1") { prop ->
            if (prop == "ro.build.version.oplusrom.display") "ColorOS 15.0" else null
        }
        assertEquals(SystemSkin.ColorOS, color.skin)
        assertEquals(15, color.skinMajor)

        val vivoOcean = DeviceProfile.resolve("vivo", "iQOO", "iq", "SP1A", "1") { prop ->
            if (prop == "ro.vivo.os.build.display.id") "OriginOS Ocean" else null
        }
        assertEquals(VendorFamily.Vivo, vivoOcean.family)
        assertEquals(SystemSkin.OriginOS, vivoOcean.skin)
        assertEquals(2, vivoOcean.skinMajor)

        val honor = DeviceProfile.resolve("HONOR", "HONOR", "magic", "UKQ1", "1") { prop ->
            if (prop == "ro.honor.version.magic") "8.0.0" else null
        }
        assertEquals(VendorFamily.Honor, honor.family)
        assertEquals(SystemSkin.MagicOS, honor.skin)
        assertEquals(8, honor.skinMajor)

        val samsung = DeviceProfile.resolve("samsung", "samsung", "s24", "UP1A", "1") { prop ->
            if (prop == "ro.build.version.oneui") "60101" else null
        }
        assertEquals(VendorFamily.Samsung, samsung.family)
        assertEquals(SystemSkin.OneUI, samsung.skin)
        assertEquals("6.1", samsung.skinVersion)
        assertEquals(6, samsung.skinMajor)
        assertFalse(samsung.needsBackgroundAutoStartHint)

        val huawei = DeviceProfile.resolve("HUAWEI", "HUAWEI", "mate", "HUAWEIM", "1") { prop ->
            if (prop == "hw_sc.build.platform.version") "4.2.0" else null
        }
        assertEquals(VendorFamily.Huawei, huawei.family)
        assertEquals(SystemSkin.HarmonyOS, huawei.skin)
        assertTrue(huawei.wirelessDebuggingLikelyMissing)

        val emui = DeviceProfile.resolve("HUAWEI", "HUAWEI", "p40", "EMUI", "1") { prop ->
            if (prop == "ro.build.version.emui") "EmotionUI_11.0.0" else null
        }
        assertEquals(SystemSkin.EMUI, emui.skin)
        assertEquals(11, emui.skinMajor)

        val emu = DeviceProfile.resolve("unknown", "unknown", "sdk_gphone64_arm64", "UE1A", "1") { null }
        assertEquals(VendorFamily.Google, emu.family)
        assertNull(emu.skin)

        val unknown = DeviceProfile.resolve("Acme", "Acme", "x1", "1", "1") { null }
        assertEquals(VendorFamily.Generic, unknown.family)
        assertEquals("Generic, skin unknown", unknown.rom)
    }
}

/* NETVM addition, 2026-12-12: the engine picked by hand. GPL-3.0; see LICENSE. */
package app.aemu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManualEngineTest {
    private fun stored(api: Int, arch: GuestArch, abi: String, settings: VmSettings = VmSettings()) = GuestImage(
        id = "t", name = "t", release = "", api = api, brand = "", model = "", skin = "", engine = Engine.KK, abi = abi, arch = arch,
        bootclasspath = "", exports = emptyMap(), dirs = emptyList(), services = emptyList(), sdcardPath = "",
        settings = settings, createdAt = 0,
    )

    private fun manual(engine: Engine) = VmSettings(manualEngine = engine.id)

    /** nothing picked by hand: the automatic choice, exactly as before */
    @Test fun automaticIsUnchanged() {
        assertEquals(Engine.KK, stored(19, GuestArch.ARM, "armeabi-v7a").effective().engine)
        assertEquals(Engine.N64, stored(28, GuestArch.ARM, "arm64-v8a").effective().engine)
        assertEquals(Engine.N64, stored(26, GuestArch.ARM, "armeabi-v7a").effective().engine)
        assertEquals(Engine.N64, stored(30, GuestArch.X86_64, "x86_64").effective().engine)
        assertEquals(Engine.GB, stored(10, GuestArch.ARM, "armeabi-v7a", VmSettings(legacyEngine = true)).effective().engine)
    }

    @Test fun manualChoiceWinsWhereTheFirmwareCanStart() {
        // 2.x: the fallback engine, without the legacy switch
        assertEquals(Engine.GB, stored(10, GuestArch.ARM, "armeabi-v7a", manual(Engine.GB)).effective().engine)
        // 4.4 32-bit: the universal engine is what automatic picks anyway
        assertEquals(Engine.KK, stored(19, GuestArch.ARM, "armeabi-v7a", manual(Engine.KK)).effective().engine)
        // 32-bit firmware of 8.0+: the native engine with qemu-arm, even with the automatic switch off
        assertEquals(Engine.N64, stored(26, GuestArch.ARM, "armeabi-v7a", VmSettings(manualEngine = Engine.N64.id, translate32 = false)).effective().engine)
        // arm64 firmware: the native engine
        assertEquals(Engine.N64, stored(30, GuestArch.ARM, "arm64-v8a", manual(Engine.N64)).effective().engine)
    }

    /** a choice the firmware cannot start is ignored: the machine still gets the automatic engine */
    @Test fun impossibleChoiceFallsBackToAutomatic() {
        // the 2.x engine on anything but 2.x
        assertEquals(Engine.KK, stored(19, GuestArch.ARM, "armeabi-v7a", manual(Engine.GB)).effective().engine)
        assertEquals(Engine.KK, stored(10, GuestArch.X86, "x86", manual(Engine.GB)).effective().engine)
        // the universal engine has no 64-bit translator
        assertEquals(Engine.N64, stored(30, GuestArch.ARM, "arm64-v8a", manual(Engine.KK)).effective().engine)
        assertEquals(Engine.N64, stored(30, GuestArch.X86_64, "x86_64", manual(Engine.KK)).effective().engine)
        // x86-32 from 8.0 and 32-bit ARM from 8.0: binder protocol 8, which the universal engine cannot serve
        assertEquals(Engine.N64, stored(26, GuestArch.X86, "x86", manual(Engine.KK)).effective().engine)
        assertEquals(Engine.N64, stored(26, GuestArch.ARM, "armeabi-v7a", manual(Engine.KK)).effective().engine)
        // a 32-bit ARM firmware of 7.x and older stays on the universal engine
        assertEquals(Engine.KK, stored(19, GuestArch.ARM, "armeabi-v7a", manual(Engine.N64)).effective().engine)
        // x86-64 before 5.0 has no native build at all
        assertEquals(Engine.N64, stored(19, GuestArch.X86_64, "x86_64", manual(Engine.N64)).effective().engine)
    }

    /** an old 32-bit firmware built for the 64-bit binder structs (Android Things 1.0, ...) needs the native engine */
    @Test fun binder64FirmwareBlocksTheUniversalEngine() {
        assertEquals(EngineBlock.UNIVERSAL_BINDER_7, stored(21, GuestArch.ARM, "armeabi-v7a").engineBlock(Engine.KK, binder64 = true))
        assertNull(stored(21, GuestArch.ARM, "armeabi-v7a").engineBlock(Engine.KK))
        assertEquals(Engine.N64, stored(21, GuestArch.ARM, "armeabi-v7a", manual(Engine.KK)).effective(binder64 = true).engine)
        assertEquals(Engine.N64, stored(21, GuestArch.ARM, "armeabi-v7a", manual(Engine.N64)).effective(binder64 = true).engine)
    }

    @Test fun everyEngineHasAReasonOrIsAvailable() {
        for (api in listOf(8, 10, 19, 21, 26, 30, 34)) {
            for (abi in listOf("armeabi-v7a", "arm64-v8a")) {
                val img = stored(api, GuestArch.ARM, abi)
                for (e in Engine.entries) {
                    val block = img.engineBlock(e)
                    // what is offered by hand always starts: the automatic engine is never blocked
                    if (e == img.autoEngine()) assertNull("api $api $abi ${e.id}", block)
                }
            }
        }
    }

    @Test fun unknownOrBlankChoiceIsAutomatic() {
        for (v in listOf("", "auto", "nonsense")) {
            assertEquals(Engine.KK, stored(19, GuestArch.ARM, "armeabi-v7a", VmSettings(manualEngine = v)).effective().engine)
        }
        assertNull(Engine.byIdOrNull(null))
        assertNull(Engine.byIdOrNull(""))
        assertNull(Engine.byIdOrNull("auto"))
        assertEquals(Engine.N64, Engine.byIdOrNull("n64"))
    }

    @Test fun choiceSurvivesTheJsonRoundTrip() {
        val img = stored(19, GuestArch.ARM, "armeabi-v7a", manual(Engine.KK))
        val back = GuestImage.fromJson(img.toJson())
        assertEquals(Engine.KK.id, back.settings.manualEngine)
        assertEquals(Engine.KK, back.effective().engine)
        // an image stored before the setting existed reads as automatic
        val json = img.toJson()
        json.getJSONObject("settings").remove("manualEngine")
        val old = GuestImage.fromJson(json)
        assertEquals("", old.settings.manualEngine)
        assertEquals(Engine.KK, old.effective().engine)
    }
}

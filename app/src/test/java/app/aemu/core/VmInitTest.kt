/* NETVM addition, 2026-12-12: the host-side start-up wrapper. GPL-3.0; see LICENSE. */
package app.aemu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** [VmInit] against a temporary directory: no Context, no device, no engine binaries. */
class VmInitTest {
    private val base: File = Files.createTempDirectory("vminit").toFile()
    private val root = File(base, "root").apply { mkdirs() }
    private val bin = File(base, "run").apply { mkdirs() }
    private val libDir = File(base, "lib").apply { mkdirs() }

    private class FakeHost(private val rootDir: File, private val binDir: File, private val nativeDir: File) : VmHostFiles {
        override val root: File get() = rootDir
        override val bin: File get() = binDir
        override fun nativeBin(name: String): File = File(nativeDir, name)
    }

    private class FakeFiles(
        private val rootDir: File,
        private val assets: Set<String>,
        private val layers: Map<String, Set<String>>,
    ) : VmEngineFiles {
        override fun hasAsset(path: String): Boolean = path in assets
        override fun layerNames(dir: String): Set<String> = layers[dir].orEmpty()
        override fun guestFile(rel: String): File = File(rootDir, rel)
        override fun install(assetPath: String, guestRel: String): Boolean {
            if (!hasAsset(assetPath)) return false
            guestFile(guestRel).apply { parentFile?.mkdirs(); writeText("x") }
            return true
        }
    }

    private class FakeEnv : VmGuestEnv {
        var argv: List<String>? = null
        var program: String? = null
        override fun cmdline(argv: List<String>): List<String> { this.argv = argv; return listOf("runner") + argv }
        override fun env(extra: Map<String, String>, program: String?): Map<String, String> {
            this.program = program
            return linkedMapOf("AEMU64_ROOT" to "/root", "EXTRA" to extra.size.toString())
        }
    }

    private class FakeLauncher : VmLauncher {
        val plans = ArrayList<VmLaunch>()
        override fun start(plan: VmLaunch): Process? { plans += plan; return null }
    }

    private fun img(api: Int, arch: GuestArch = GuestArch.ARM, abi: String = "armeabi-v7a", settings: VmSettings = VmSettings()) =
        GuestImage(
            id = "t", name = "t", release = "", api = api, brand = "", model = "", skin = "", engine = Engine.KK, abi = abi, arch = arch,
            bootclasspath = "", exports = emptyMap(), dirs = emptyList(), services = emptyList(), sdcardPath = "",
            settings = settings, createdAt = 0,
        )

    /** a host executable in nativeLibraryDir; [executable] false leaves it there without the right to run it */
    private fun nativeBin(name: String, executable: Boolean = true): File =
        File(libDir, name).apply { writeText("x"); setExecutable(executable) }

    /** a tree with a 64-bit side: the native engine runs the firmware's own arm64 code and needs no translator */
    private fun tree64() { File(root, "system/lib64/libc.so").apply { parentFile?.mkdirs(); writeText("x") } }

    private fun newVm(
        assets: Set<String> = emptySet(),
        layers: Map<String, Set<String>> = emptyMap(),
        env: VmGuestEnv? = null,
        launcher: VmLauncher = FakeLauncher(),
        tuning: VmResourceTuning = VmResourceTuning.Unchanged,
    ) = VmInit(FakeHost(root, bin, libDir), FakeFiles(root, assets, layers), env, launcher, tuning)

    private val n64Layers = mapOf("engines/n64-gl" to setOf("a"), "engines/n64-30" to setOf("b"))

    /** the native engine of an arm64 firmware of API 30, everything in place */
    private fun arm64Ready(): VmInit {
        tree64()
        nativeBin("libaemu64_30.so")
        nativeBin("libbinderd64_30.so")
        return newVm(layers = n64Layers)
    }

    @Test fun theModeFollowsTheEngineTheFirmwareStartsOn() {
        val vm = newVm()
        assertEquals(VmMode.NATIVE_ARM64, vm.mode(img(30, abi = "arm64-v8a")))
        assertEquals(VmMode.TRANSLATED, vm.mode(img(19)))
        assertEquals(VmMode.TRANSLATED, vm.mode(img(10, settings = VmSettings(legacyEngine = true))))
        assertEquals(VmMode.NATIVE_ARM64, VmMode.of(Engine.N64))
        assertEquals(VmMode.TRANSLATED, VmMode.of(Engine.KK))
        assertEquals(VmMode.TRANSLATED, VmMode.of(Engine.GB))
    }

    @Test fun aModeTheFirmwareCannotStartOnIsRefusedWithItsReason() {
        val vm = newVm()
        assertEquals(EngineBlock.UNIVERSAL_NO_64BIT, vm.blockReason(img(30, abi = "arm64-v8a"), VmMode.TRANSLATED))
        assertEquals(EngineBlock.NATIVE_NEEDS_NEWER, vm.blockReason(img(19), VmMode.NATIVE_ARM64))
        assertNull(vm.blockReason(img(30, abi = "arm64-v8a"), VmMode.NATIVE_ARM64))
        assertNull(vm.engineFor(img(30, abi = "arm64-v8a"), VmMode.TRANSLATED))
        assertEquals(Engine.N64, vm.engineFor(img(30, abi = "arm64-v8a"), VmMode.NATIVE_ARM64))
        // the translated mode is the universal engine wherever it can start; the 2.x fallback stays a choice by hand
        assertEquals(Engine.KK, vm.engineFor(img(19), VmMode.TRANSLATED))
        assertEquals(Engine.KK, vm.engineFor(img(10), VmMode.TRANSLATED))
        assertEquals(EngineBlock.LEGACY_NEEDS_2X, img(19).engineBlock(Engine.GB))
    }

    @Test fun switchingModeSetsTheManualEngineAndLeavesAnImpossibleChoiceAlone() {
        val vm = newVm()
        assertEquals(Engine.KK.id, vm.switchTo(img(19), VmMode.TRANSLATED).settings.manualEngine)
        assertEquals(Engine.N64.id, vm.switchTo(img(30, abi = "arm64-v8a"), VmMode.NATIVE_ARM64).settings.manualEngine)
        // 2.x: the universal engine starts it too (the 2.x fallback is a choice by hand)
        assertEquals(Engine.KK.id, vm.switchTo(img(10), VmMode.TRANSLATED).settings.manualEngine)
        // what the firmware cannot start on: the machine stays exactly as it was
        val arm64 = img(30, abi = "arm64-v8a")
        assertSame(arm64, vm.switchTo(arm64, VmMode.TRANSLATED))
        val old = img(19)
        assertSame(old, vm.switchTo(old, VmMode.NATIVE_ARM64))
        // and what it got starts on that mode
        assertEquals(VmMode.NATIVE_ARM64, vm.mode(vm.switchTo(arm64, VmMode.NATIVE_ARM64)))
        assertEquals(VmMode.TRANSLATED, vm.mode(vm.switchTo(old, VmMode.TRANSLATED)))
    }

    @Test fun theNativeEngineNeedsItsRunnerBinderDaemonAndLayers() {
        val pre = arm64Ready().preflight(img(30, abi = "arm64-v8a"))
        assertEquals(VmMode.NATIVE_ARM64, pre.mode)
        assertEquals(Engine.N64, pre.engine)
        assertEquals("30", pre.kernel?.tag)
        assertTrue(pre.blocking.toString(), pre.ok)
        assertTrue(pre.toInstall.isEmpty())
    }

    @Test fun aMissingOrNonExecutableHostBinaryBlocksTheStart() {
        val vm = arm64Ready()
        File(libDir, "libaemu64_30.so").delete()
        val missing = vm.preflight(img(30, abi = "arm64-v8a"))
        assertFalse(missing.ok)
        assertEquals(listOf("libaemu64_30.so"), missing.missingBins)

        nativeBin("libaemu64_30.so")
        File(libDir, "libbinderd64_30.so").setExecutable(false)
        val blocked = newVm(layers = n64Layers).preflight(img(30, abi = "arm64-v8a"))
        assertFalse(blocked.ok)
        assertEquals(listOf("libbinderd64_30.so"), blocked.notExecutable)
    }

    @Test fun anEngineLayerTheApkDoesNotCarryBlocksTheStart() {
        tree64()
        nativeBin("libaemu64_30.so")
        nativeBin("libbinderd64_30.so")
        val pre = newVm(layers = mapOf("engines/n64-gl" to setOf("a"))).preflight(img(30, abi = "arm64-v8a"))
        assertEquals(listOf("engines/n64-30"), pre.missingAssets)
        assertFalse(pre.ok)
    }

    @Test fun a32BitOnlyTreeOnTheNativeEngineNeedsQemuArm() {
        // a tree with no 64-bit side: every program of it runs in qemu-arm
        val layers = mapOf("engines/n64-gl" to setOf("a"), "engines/n64-26" to setOf("b"))
        val pre = newVm(layers = layers).preflight(img(26))
        assertEquals(Engine.N64, pre.engine)
        assertTrue(pre.missingBins.contains("libqemu_arm.so"))
        nativeBin("libaemu64_26.so")
        nativeBin("libbinderd64_26.so")
        assertFalse(newVm(layers = layers).preflight(img(26)).ok)
        nativeBin("libqemu_arm.so")
        assertTrue(newVm(layers = layers).preflight(img(26)).ok)
    }

    @Test fun anX86FirmwareOnTheNativeEngineNeedsItsTranslators() {
        val pre = newVm(layers = n64Layers).preflight(img(30, GuestArch.X86_64, "x86_64"))
        assertEquals(Engine.N64, pre.engine)
        assertTrue(pre.missingBins.contains("libqemu_x86_64.so"))
        // no 32-bit side in the tree: qemu-i386 is not asked for
        assertFalse(pre.missingBins.contains("libqemu_i386.so"))
        assertTrue(pre.notes.any { it.contains("libqemu_i386.so") })
        nativeBin("libaemu64_30.so")
        nativeBin("libbinderd64_30.so")
        nativeBin("libqemu_x86_64.so")
        assertTrue(newVm(layers = n64Layers).preflight(img(30, GuestArch.X86_64, "x86_64")).ok)
    }

    @Test fun theTranslatedEngineNeedsItsTranslatorBinderDaemonAndLayer() {
        val pre = newVm().preflight(img(19))
        assertEquals(VmMode.TRANSLATED, pre.mode)
        assertEquals(Engine.KK, pre.engine)
        assertNull(pre.kernel)
        assertTrue(pre.missingBins.contains(ARM_TRANSLATOR))
        assertTrue(pre.missingBins.contains("libbinderd_kk.so"))
        assertEquals(listOf("engines/kk"), pre.missingAssets)

        nativeBin(ARM_TRANSLATOR)
        nativeBin("libbinderd_kk.so")
        val ok = newVm(layers = mapOf("engines/kk" to setOf("libGLES.so"))).preflight(img(19))
        assertTrue(ok.blocking.toString(), ok.ok)
        // the property-area runner and the GL server are not required
        assertTrue(ok.notes.any { it.contains("libdhdrun_kk.so") })
    }

    @Test fun anX86FirmwareOnTheTranslatedEngineNotesItsMissingHelperLibraries() {
        nativeBin(GuestArch.X86.qemuLib)
        nativeBin("libbinderd_kk.so")
        val pre = newVm(layers = mapOf("engines/kk" to setOf("libGLES.so"))).preflight(img(19, GuestArch.X86, "x86"))
        assertTrue(pre.blocking.toString(), pre.ok)
        assertTrue(pre.notes.any { it.contains("engines/kk-x86") })
    }

    @Test fun aGuestFileMissingFromTheTreeIsReportedAndInstalledOnDemand() {
        nativeBin(ARM_TRANSLATOR)
        nativeBin("libbinderd_kk.so")
        val vm = newVm(assets = setOf("engines/kk/libGLES.so"), layers = mapOf("engines/kk" to setOf("libGLES.so")))
        val img = img(19)
        val pre = vm.preflight(img)
        assertTrue(pre.ok)                       // a file not in the tree yet does not block: it is to be installed
        assertEquals(listOf("system/lib/egl/libGLES.so"), pre.toInstall)

        // nothing is installed by the preflight itself
        assertFalse(File(root, "system/lib/egl/libGLES.so").isFile)
        val installed = vm.installMissing(img, pre)
        assertEquals(listOf("system/lib/egl/libGLES.so"), installed)
        assertTrue(File(root, "system/lib/egl/libGLES.so").isFile)
        assertTrue(vm.preflight(img).toInstall.isEmpty())
    }

    @Test fun thePlanCarriesTheRunnerCommandLineEnvironmentAndRunDirectory() {
        arm64Ready()
        val env = FakeEnv()
        val launcher = FakeLauncher()
        val vm = newVm(layers = n64Layers, env = env, launcher = launcher)
        val img = img(30, abi = "arm64-v8a")
        val plan = vm.plan(img, listOf("/system/bin/servicemanager"), mapOf("DHD_UID" to "1000"), "/system/bin/servicemanager")
        assertEquals(listOf("runner", "/system/bin/servicemanager"), plan?.argv)
        assertEquals(mapOf("AEMU64_ROOT" to "/root", "EXTRA" to "1"), plan?.env)
        assertEquals(bin, plan?.cwd)
        assertEquals(listOf("/system/bin/servicemanager"), env.argv)
        assertEquals("/system/bin/servicemanager", env.program)

        assertNull(vm.start(plan!!))
        assertEquals(listOf(plan), launcher.plans)
    }

    @Test fun thereIsNoPlanForAMachineThatMustNotStart() {
        tree64()
        val env = FakeEnv()
        // nothing in nativeLibraryDir: the native engine has no runner
        assertNull(newVm(layers = n64Layers, env = env).plan(img(30, abi = "arm64-v8a"), listOf("/system/bin/sh")))
        assertNull(env.argv)
        // no guest environment at all: preflight only
        assertNull(arm64Ready().plan(img(30, abi = "arm64-v8a"), listOf("/system/bin/sh")))
    }

    /** the placeholder for dynamic CPU / RAM changes nothing yet */
    @Test fun theResourceTuningPlaceholderChangesNothing() {
        nativeBin(ARM_TRANSLATOR)
        nativeBin("libbinderd_kk.so")
        val layers = mapOf("engines/kk" to setOf("libGLES.so"))
        val img = img(19)
        val plain = newVm(layers = layers, env = FakeEnv()).plan(img, listOf("/system/bin/sh"))
        val tuned = newVm(layers = layers, env = FakeEnv(), tuning = object : VmResourceTuning {
            override val cpuCores = 8
            override val ramMb = 8192
        }).plan(img, listOf("/system/bin/sh"))
        assertEquals(plain?.env, tuned?.env)
        assertEquals(plain?.argv, tuned?.argv)
    }
}

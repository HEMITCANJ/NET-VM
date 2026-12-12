/* NETVM addition, 2026-12-12: host-side start-up wrapper (Module 3). GPL-3.0; see LICENSE. */
package app.aemu.core

import android.content.Context
import java.io.File

/**
 * The two ways a machine runs here. There is no hypervisor: both run on the phone's own kernel, and the difference is
 * only whether the firmware's code is translated.
 */
enum class VmMode(
    /** the engines this mode may use, best first */
    val engines: List<Engine>,
) {
    /** the guest's own arm64 code runs on the phone ([Engine.N64], native/guest64) */
    NATIVE_ARM64(listOf(Engine.N64)),
    /** the guest's code is translated by QEMU ([Engine.KK] universal, [Engine.GB] for 2.x) */
    TRANSLATED(listOf(Engine.KK, Engine.GB));

    companion object {
        fun of(engine: Engine): VmMode = if (engine == Engine.N64) NATIVE_ARM64 else TRANSLATED
    }
}

/** The host files VmInit looks at. The app backs it with [VmPaths]; a test with a directory of its own. */
interface VmHostFiles {
    /** the firmware tree */
    val root: File
    /** the working directory of the guest processes (sockets, logs) */
    val bin: File
    /** a lib*.so of nativeLibraryDir, which is where every host executable lives */
    fun nativeBin(name: String): File
}

/** The engine's guest-side files: what the APK carries and what is already in the firmware tree. */
interface VmEngineFiles {
    /** the APK carries this asset path ("engines/n64-34/...") */
    fun hasAsset(path: String): Boolean
    /** every file name a layer directory ships, whatever the architecture (empty when there is no such directory) */
    fun layerNames(dir: String): Set<String>
    /** a file of the firmware tree, by its path under the root */
    fun guestFile(rel: String): File
    /** copies one asset into the tree; false when it could not */
    fun install(assetPath: String, guestRel: String): Boolean
}

/** How the guest's command line and environment are built. The app passes a [GuestRunner]; a test a fake. */
interface VmGuestEnv {
    fun cmdline(argv: List<String>): List<String>
    fun env(extra: Map<String, String>, program: String?): Map<String, String>
}

/** [GuestRunner] behind [VmGuestEnv]: nothing of the runner's own logic is repeated here. */
class GuestRunnerEnv(private val runner: GuestRunner) : VmGuestEnv {
    override fun cmdline(argv: List<String>): List<String> = runner.cmdline(argv)
    override fun env(extra: Map<String, String>, program: String?): Map<String, String> = runner.env(extra, program)
}

/** What a guest process is started with. */
data class VmLaunch(val argv: List<String>, val env: Map<String, String>, val cwd: File)

/** Starts a guest process. The app uses [ProcessBuilderLauncher]; a test records the plan instead. */
fun interface VmLauncher {
    /** the started process, or null when it could not be started */
    fun start(plan: VmLaunch): Process?
}

/** The ProcessBuilder start of [GuestRunner.run] and GuestVm: a cleared environment, the plan's own, in the run directory. */
object ProcessBuilderLauncher : VmLauncher {
    override fun start(plan: VmLaunch): Process? = runCatching {
        val pb = ProcessBuilder(plan.argv).directory(plan.cwd).redirectErrorStream(true)
        pb.environment().clear()
        pb.environment().putAll(plan.env)
        pb.start()
    }.getOrNull()
}

/**
 * Placeholder for the "dynamic CPU / RAM" of the design: there is nothing to apply it with (no hypervisor, the guest
 * shares the phone's kernel), so [VmInit] only carries it. The RAM the guest is told it has today comes from
 * [VmSettings.ramMb] through GuestRunner.env() (AEMU_RAM_KB).
 */
interface VmResourceTuning {
    /** 0 = leave as it is */
    val cpuCores: Int
    /** 0 = leave as it is */
    val ramMb: Int

    object Unchanged : VmResourceTuning {
        override val cpuCores: Int = 0
        override val ramMb: Int = 0
    }
}

/** What has to be true before a machine is started, and what is missing when it is not. */
data class VmPreflight(
    val mode: VmMode,
    val engine: Engine,
    /** the native engine's kernel; null on the translated engines */
    val kernel: Kernel64?,
    /** host executables that are not in nativeLibraryDir */
    val missingBins: List<String>,
    /** host executables that are there but cannot be executed */
    val notExecutable: List<String>,
    /** engine layers the APK does not carry */
    val missingAssets: List<String>,
    /** guest files the engine needs that are not in the tree yet */
    val toInstall: List<String>,
    val notes: List<String>,
) {
    /** everything that must stop the start */
    val blocking: List<String> get() = missingBins + notExecutable + missingAssets
    val ok: Boolean get() = blocking.isEmpty()
}

/**
 * The host-side start-up of one machine: which engine a mode means for its firmware, what has to be in place before it
 * starts, and the command line and environment its processes are started with.
 *
 * Everything decidable stays here in plain Kotlin, so it can be covered by JVM tests; the host is reached through
 * [VmHostFiles] / [VmEngineFiles] / [VmGuestEnv] / [VmLauncher] only. Nothing in here changes a running machine: the
 * boot itself stays GuestVm's.
 */
class VmInit(
    private val host: VmHostFiles,
    private val files: VmEngineFiles,
    /** null: preflight only, no launch plan */
    private val guestEnv: VmGuestEnv? = null,
    private val launcher: VmLauncher = ProcessBuilderLauncher,
    @Suppress("unused") private val tuning: VmResourceTuning = VmResourceTuning.Unchanged,
) {
    /** The mode the machine starts in. */
    fun mode(img: GuestImage, binder64: Boolean = false): VmMode = VmMode.of(img.effective(binder64).engine)

    /** Why [mode] cannot run this firmware, or null when it can (the reason of the mode's first engine). */
    fun blockReason(img: GuestImage, mode: VmMode, binder64: Boolean = false): EngineBlock? =
        img.engineBlock(mode.engines.first(), binder64)

    /** The engine [mode] means for this firmware, or null when the firmware cannot start on any of them. */
    fun engineFor(img: GuestImage, mode: VmMode, binder64: Boolean = false): Engine? =
        mode.engines.firstOrNull { img.engineBlock(it, binder64) == null }

    /**
     * The machine switched to [mode]: its manual engine choice ([VmSettings.manualEngine]). A mode the firmware cannot
     * start on leaves the machine exactly as it was. Nothing is saved here; the caller stores what it gets.
     */
    fun switchTo(img: GuestImage, mode: VmMode, binder64: Boolean = false): GuestImage {
        val engine = engineFor(img, mode, binder64) ?: return img
        return img.copy(settings = img.settings.copy(manualEngine = engine.id))
    }

    /** What the chosen engine needs before it starts. */
    fun preflight(img: GuestImage, binder64: Boolean = false): VmPreflight {
        val engine = img.effective(binder64).engine
        val mode = VmMode.of(engine)
        val kernel = if (engine == Engine.N64) Kernel64.forApi(img.api) else null
        val notes = ArrayList<String>()

        val bins = requiredBins(img, engine, kernel, notes)
        val missing = ArrayList<String>()
        val notExecutable = ArrayList<String>()
        for (n in bins) {
            val f = host.nativeBin(n)
            when {
                !f.isFile -> missing += n
                !f.canExecute() -> notExecutable += n
            }
        }

        val missingAssets = ArrayList<String>()
        for (dir in requiredLayers(img, engine, kernel, notes)) if (files.layerNames(dir).isEmpty()) missingAssets += dir

        return VmPreflight(mode, engine, kernel, missing, notExecutable, missingAssets,
            pendingGuestFiles(img, engine), notes)
    }

    /**
     * Installs the guest files [preflight] found missing, and returns the ones that were installed. Nothing is
     * installed unless this is called: the tree fixer of the boot still owns the tree.
     */
    fun installMissing(img: GuestImage, preflight: VmPreflight): List<String> {
        val out = ArrayList<String>()
        for (rel in preflight.toInstall) {
            val asset = assetOfGuestFile(img, preflight.engine, rel) ?: continue
            if (files.install(asset, rel)) out += rel
        }
        return out
    }

    /**
     * The command line, environment and directory one guest process starts with, or null when the machine must not
     * start ([VmPreflight.blocking]) or no [VmGuestEnv] was given. The environment is the runner's own.
     */
    fun plan(
        img: GuestImage,
        argv: List<String>,
        extra: Map<String, String> = emptyMap(),
        program: String? = null,
        binder64: Boolean = false,
    ): VmLaunch? {
        val env = guestEnv ?: return null
        val pre = preflight(img, binder64)
        if (!pre.ok) return null
        return VmLaunch(env.cmdline(argv), env.env(extra, program), host.bin)
    }

    /** Starts a plan made by [plan]. */
    fun start(plan: VmLaunch): Process? = launcher.start(plan)

    /** Host executables the engine cannot start without; what is merely useful goes to [notes]. */
    private fun requiredBins(img: GuestImage, engine: Engine, kernel: Kernel64?, notes: MutableList<String>): List<String> = buildList {
        val arch = img.arch
        if (engine == Engine.N64) {
            val k = kernel ?: Kernel64.forApi(img.api)
            add(k.runner)
            add(k.binderd)
            if (arch.foreign) {
                // x86-64: the 64-bit translator is a must, the 32-bit one only where the firmware has a 32-bit side
                val lib64 = arch.n64Lib64
                if (lib64 != null) {
                    add(lib64)
                    if (has32BitSide(host.root)) add(arch.n64Lib32) else notes += "no 32-bit side: ${arch.n64Lib32} not needed"
                } else add(arch.n64Lib32)
            } else if (isPure32Tree(host.root)) {
                // every program of a 32-bit-only tree runs in qemu-arm
                add(arch.n64Lib32)
            }
        } else {
            add(arch.translator(engine))
            add(engine.binderd)
            // the property-area runner is used only where it is executable (GuestRunner.cmdline); the GL server is
            // replaced by the open bridge on some configurations (GuestVm.glUp)
            if (!host.nativeBin(engine.runner).canExecute()) notes += "${engine.runner} is not executable: guest programs start without it"
            notes += "GL server ${engine.glserverd} is optional (the open bridge may serve the guest instead)"
        }
    }

    /** Engine layers the APK must carry; an architecture's own set, where there is none, only goes to [notes]. */
    private fun requiredLayers(img: GuestImage, engine: Engine, kernel: Kernel64?, notes: MutableList<String>): List<String> = buildList {
        if (engine == Engine.N64) {
            addAll((kernel ?: Kernel64.forApi(img.api)).assets)
        } else {
            add("engines/${engine.id}")
            if (img.arch.foreign) {
                val own = "engines/${engine.id}${img.arch.assetSuffix}"
                if (files.layerNames(own).isEmpty()) notes += "no $own in this build: the guest starts without ${img.arch.id} helper libraries"
            }
        }
    }

    /** Guest files of the engine that are not in the tree yet. */
    private fun pendingGuestFiles(img: GuestImage, engine: Engine): List<String> {
        if (engine == Engine.N64) return emptyList()     // the tree fixer installs the kernel's files by release
        val rel = "system/lib/egl/${engine.guestGles}"
        if (files.guestFile(rel).isFile) return emptyList()
        return if (assetOfGuestFile(img, engine, rel) != null) listOf(rel) else emptyList()
    }

    /** The asset a guest file of the translated engines is installed from, or null when the APK has none. */
    private fun assetOfGuestFile(img: GuestImage, engine: Engine, rel: String): String? {
        if (engine == Engine.N64) return null
        val name = rel.substringAfterLast('/')
        if (engine.guestGles != name) return null
        val base = "engines/${engine.id}"
        val own = base + img.arch.assetSuffix
        val path = if (img.arch != GuestArch.ARM && files.hasAsset("$own/$name")) "$own/$name" else "$base/$name"
        return path.takeIf { files.hasAsset(it) }
    }
}

/** [VmPaths] behind [VmHostFiles]. */
class VmPathsHost(private val paths: VmPaths) : VmHostFiles {
    override val root: File get() = paths.root
    override val bin: File get() = paths.bin
    override fun nativeBin(name: String): File = paths.nativeBin(name)
}

/** The APK's engine assets behind [VmEngineFiles]. */
class EngineAssetsFiles(private val ctx: Context, private val paths: VmPaths) : VmEngineFiles {
    override fun hasAsset(path: String): Boolean = runCatching { EngineAssets.exists(ctx, path) }.getOrDefault(false)

    override fun layerNames(dir: String): Set<String> =
        runCatching { EngineAssets.layerNames(ctx, dir) }.getOrDefault(emptySet())

    override fun guestFile(rel: String): File = File(paths.root, rel)

    override fun install(assetPath: String, guestRel: String): Boolean = runCatching {
        val dst = File(paths.root, guestRel)
        if (dst.isFile && dst.length() == EngineAssets.size(ctx, assetPath)) return@runCatching true
        dst.parentFile?.mkdirs()
        EngineAssets.open(ctx, assetPath).use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
        true
    }.getOrDefault(false)
}

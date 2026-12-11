package net.netvm.app.core.engine

import android.content.Context
import kotlinx.serialization.json.Json
import java.io.File

/** Thrown when the engine cannot be started. */
class EngineException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Locates and starts the guest engine.
 *
 * The engine itself is a native executable that ships separately from the APK, so NETVM must not
 * assume it is there: [locate] returns null when it is missing and the caller reports that as an
 * actionable state rather than the VM pretending to boot.
 *
 * The launch spec is written next to the executable as JSON, which is the contract between this
 * layer and the native side — everything the guest needs (images, geometry, SELinux mode, adb) is
 * in that one document, so the native code never has to re-derive it.
 */
object EngineRuntime {

    /** Directory under the app's data dir where the engine executable lives. */
    const val ENGINE_DIR = "engines"

    /** Executable names tried, in order. */
    val EXECUTABLE_NAMES = listOf("aemu", "netvm-engine", "qemu-system-aarch64")

    const val SPEC_FILE_NAME = "launch-spec.json"

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** The engine executable, or null when no engine has been installed into this build. */
    fun locate(context: Context): File? {
        val dir = File(context.filesDir, ENGINE_DIR)
        if (!dir.isDirectory) return null
        return EXECUTABLE_NAMES.asSequence()
            .map { File(dir, it) }
            .firstOrNull { it.isFile && it.canExecute() }
    }

    /** Human-readable explanation for [locate] returning null. */
    fun missingReason(): String =
        "No engine runtime found in files/$ENGINE_DIR " +
            "(looked for ${EXECUTABLE_NAMES.joinToString()}). " +
            "Install an engine before starting a virtual machine."

    /** Writes the launch contract for the native side and returns the file it wrote. */
    fun writeSpec(context: Context, spec: LaunchSpec, targetDir: File): File {
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw EngineException("cannot create ${targetDir.absolutePath}")
        }
        val file = File(targetDir, SPEC_FILE_NAME)
        try {
            file.writeText(json.encodeToString(LaunchSpec.serializer(), spec))
        } catch (e: Exception) {
            throw EngineException("cannot write the launch spec: ${e.message}", e)
        }
        return file
    }

    fun readSpec(file: File): LaunchSpec = try {
        json.decodeFromString(LaunchSpec.serializer(), file.readText())
    } catch (e: Exception) {
        throw EngineException("cannot read ${file.name}: ${e.message}", e)
    }

    /**
     * Starts the engine process.
     *
     * Working directory is the VM's own directory so the guest's disk images, writable overlay and
     * logs all resolve relative to it, and stdout/stderr are redirected to a log the UI can show.
     */
    fun launch(
        executable: File,
        spec: LaunchSpec,
        vmDir: File,
        logFile: File,
    ): Process {
        if (!executable.canExecute()) {
            throw EngineException("${executable.name} is not executable")
        }

        val command = buildList {
            add(executable.absolutePath)
            add("--spec")
            add(File(vmDir, SPEC_FILE_NAME).absolutePath)
            add("--workdir")
            add(vmDir.absolutePath)
        }

        return try {
            ProcessBuilder(command)
                .directory(vmDir)
                .redirectOutput(logFile)
                .redirectErrorStream(true)
                .start()
        } catch (e: java.io.IOException) {
            throw EngineException("could not start ${executable.name}: ${e.message}", e)
        }
    }
}

package net.netvm.app.core.vm

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File

/** Persistence boundary for virtual machines. */
interface VmRepository {
    suspend fun list(): List<VirtualMachine>
    suspend fun get(id: VmId): VirtualMachine?
    suspend fun save(vm: VirtualMachine)
    suspend fun delete(id: VmId)
}

class VmRepositoryException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * One JSON document per VM under [directory].
 *
 * A per-VM file rather than a single database keeps a half-written record from taking the whole
 * library with it, and makes the VM directory directly inspectable when debugging an import.
 */
class FileVmRepository(
    private val directory: File,
    private val json: Json = DEFAULT_JSON,
) : VmRepository {

    init {
        if (!directory.exists() && !directory.mkdirs()) {
            throw VmRepositoryException("cannot create VM directory ${directory.absolutePath}")
        }
    }

    override suspend fun list(): List<VirtualMachine> {
        val files = directory.listFiles { f -> f.isFile && f.name.endsWith(SUFFIX) } ?: return emptyList()
        // A corrupt record must not hide every other VM from the library screen.
        return files.mapNotNull { file ->
            runCatching { read(file) }
                .onFailure { it.printStackTrace() }
                .getOrNull()
        }.sortedByDescending { it.updatedAtEpochMs }
    }

    override suspend fun get(id: VmId): VirtualMachine? {
        val file = fileFor(id)
        return if (file.isFile) read(file) else null
    }

    override suspend fun save(vm: VirtualMachine) {
        val target = fileFor(vm.id)
        // Write-then-rename so a crash mid-write leaves the previous record intact.
        val tmp = File(directory, target.name + TMP_SUFFIX)
        try {
            tmp.writeText(json.encodeToString(VirtualMachine.serializer(), vm))
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) {
                    throw VmRepositoryException("cannot move ${tmp.name} into place")
                }
            }
        } catch (e: SerializationException) {
            tmp.delete()
            throw VmRepositoryException("cannot serialise VM '${vm.id}': ${e.message}", e)
        } catch (e: java.io.IOException) {
            tmp.delete()
            throw VmRepositoryException("cannot write VM '${vm.id}': ${e.message}", e)
        }
    }

    override suspend fun delete(id: VmId) {
        val file = fileFor(id)
        if (file.isFile && !file.delete()) {
            throw VmRepositoryException("cannot delete ${file.name}")
        }
    }

    private fun read(file: File): VirtualMachine =
        json.decodeFromString(VirtualMachine.serializer(), file.readText())

    private fun fileFor(id: VmId): File = File(directory, id.value + SUFFIX)

    companion object {
        const val SUFFIX = ".json"
        const val TMP_SUFFIX = ".tmp"

        val DEFAULT_JSON: Json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

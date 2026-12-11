package net.netvm.app.core.transfer

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GuestPathsTest {

    @get:Rule
    val folder = TemporaryFolder()

    // Lazy: the rule only creates the temp root in before(), and newFolder refuses to re-create
    // a directory, so this must be built once on first use rather than on every property read.
    private val root: File by lazy { folder.newFolder("vm-root") }

    @Test
    fun `resolves a normal absolute guest path inside the root`() {
        val root = root
        val resolved = GuestPaths.resolve(root, "/data/local/tmp/foo.txt")

        assertThat(resolved.path).startsWith(root.canonicalPath)
        assertThat(resolved.name).isEqualTo("foo.txt")
    }

    @Test
    fun `a leading slash is treated as relative to the VM root, not the host root`() {
        val resolved = GuestPaths.resolve(root, "/system/build.prop")

        // Must land under the VM directory, never at the host's real /system.
        assertThat(resolved.path).startsWith(root.canonicalPath)
        assertThat(resolved).isNotEqualTo(File("/system/build.prop"))
    }

    @Test
    fun `rejects a path that climbs out with dot dot`() {
        val root = root

        assertThrows(TransferException::class.java) {
            GuestPaths.resolve(root, "/../../../../etc/passwd")
        }
    }

    @Test
    fun `rejects a path climbing out through a nested directory`() {
        val root = root

        assertThrows(TransferException::class.java) {
            GuestPaths.resolve(root, "/a/b/../../../../secret")
        }
    }

    @Test
    fun `rejects a blank path`() {
        assertThrows(TransferException::class.java) { GuestPaths.resolve(root, "   ") }
        assertThrows(TransferException::class.java) { GuestPaths.resolve(root, "/") }
    }

    @Test
    fun `rejects a sibling directory with a shared prefix`() {
        // /vm-root-evil shares the string prefix of /vm-root; a naive startsWith check would let
        // this through, so it is exactly the case to pin down.
        val root = folder.newFolder("vm-root")
        val sibling = File(folder.root, "vm-root-evil")
        sibling.mkdirs()
        File(sibling, "secrets.txt").writeText("x")

        assertThrows(TransferException::class.java) {
            GuestPaths.resolve(root, "../vm-root-evil/secrets.txt")
        }
    }

    @Test
    fun `round-trips a path back to guest form`() {
        val root = root
        val file = File(root, "media/photos/pic.jpg")
        file.parentFile.mkdirs()
        file.writeText("x")

        assertThat(GuestPaths.toGuestPath(root, file)).isEqualTo("/media/photos/pic.jpg")
    }

    @Test
    fun `rejects a path that does not exist when copying`() {
        val missing = File(folder.root, "nope.bin")

        assertThrows(TransferException::class.java) {
            FileTransfer.copyFile(missing, File(folder.root, "out.bin"))
        }
    }

    @Test
    fun `refuses to clobber an existing target unless overwrite is set`() {
        val source = folder.newFile("source.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val target = folder.newFile("target.bin").apply { writeText("old") }

        assertThrows(TransferException::class.java) {
            FileTransfer.copyFile(source, target, overwrite = false)
        }
        assertThat(target.readText()).isEqualTo("old")

        val result = FileTransfer.copyFile(source, target, overwrite = true)
        assertThat(result.bytesCopied).isEqualTo(3L)
        assertThat(target.readBytes()).isEqualTo(byteArrayOf(1, 2, 3))
    }

    @Test
    fun `copy creates missing parent directories`() {
        val source = folder.newFile("source2.bin").apply { writeBytes(ByteArray(10) { it.toByte() }) }
        val target = File(folder.root, "nested/deeper/target.bin")

        FileTransfer.copyFile(source, target)

        assertThat(target.isFile).isTrue()
        assertThat(target.length()).isEqualTo(10L)
    }

    @Test
    fun `copy detects a short stream instead of silently succeeding`() {
        val source = folder.newFile("short.bin").apply { writeBytes(byteArrayOf(1, 2)) }
        val target = File(folder.root, "short-out.bin")

        val thrown = assertThrows(TransferException::class.java) {
            source.inputStream().use { input ->
                target.outputStream().use { output ->
                    FileTransfer.copy(input, output, expectedBytes = 999L)
                }
            }
        }

        assertThat(thrown).hasMessageThat().contains("999")
        assertThat(thrown).hasMessageThat().contains("truncated")
    }
}

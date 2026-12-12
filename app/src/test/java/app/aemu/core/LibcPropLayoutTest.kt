package app.aemu.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibcPropLayoutTest {

    /**
     * Builds a minimal ELF32/x86 binary with a `__system_property_read_compat` symbol whose body
     * contains the two instruction patterns the detector looks for: a `mov r,[r+0x80]` load and an
     * `add r,0x84` value-start displacement.
     */
    private fun libc(): ByteArray {
        val code = byteArrayOf(
            0x8B.toByte(), 0x40.toByte(), 0x80.toByte(),   // mov eax,[eax+0x80]  → load disp 0x80
            0x05.toByte(), 0x84.toByte(), 0, 0, 0,          // add eax,0x84         → add disp 0x84
            0xC3.toByte(),                                   // ret
        )
        return buildMinimalElf(code)
    }

    /** Builds a 2-section ELF32 with a .symtab referencing a .strtab that names the compat symbol. */
    private fun buildMinimalElf(code: ByteArray): ByteArray {
        val symName = "__system_property_read_compat"
        val symNameBytes = symName.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0)

        // Layout: [ELF hdr 52][code][pad4][symtab 16][pad4][strtab][pad4][shdr 80 (2×40)]
        val codeOff = 52
        val padCode = (4 - (codeOff + code.size) % 4) % 4
        val symOff = codeOff + code.size + padCode
        val strOff = symOff + 16
        val padStr = (4 - (strOff + symNameBytes.size) % 4) % 4
        val shOff = strOff + symNameBytes.size + padStr
        val totalSize = shOff + 80

        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        val arr = buf.array()

        // ELF header
        arr[0] = 0x7f.toByte(); arr[1] = 'E'.code.toByte(); arr[2] = 'L'.code.toByte(); arr[3] = 'F'.code.toByte()
        arr[4] = 1; arr[5] = 1
        buf.putShort(18, 3.toShort())     // EM_386
        buf.putInt(32, shOff)             // e_shoff
        buf.putShort(46, 40.toShort())    // e_shentsize
        buf.putShort(48, 2.toShort())     // e_shnum = 2 sections

        // Code
        code.copyInto(arr, codeOff)

        // Symtab entry
        buf.putInt(symOff, 0)             // st_name → offset 0 in strtab
        buf.putInt(symOff + 4, codeOff)   // st_value
        buf.putInt(symOff + 8, code.size) // st_size
        arr[symOff + 12] = 0x12.toByte()  // st_info = STB_GLOBAL|STT_FUNC
        buf.putShort(symOff + 14, 1.toShort()) // st_shndx

        // Strtab content
        symNameBytes.copyInto(arr, strOff)

        // Section header 0: .symtab (type=2 SHT_SYMTAB), link=1 (strtab)
        val sh0 = shOff
        buf.putInt(sh0 + 4, 2)            // sh_type = SHT_SYMTAB
        buf.putInt(sh0 + 12, symOff)      // sh_offset
        buf.putInt(sh0 + 16, 16)          // sh_size (1 entry × 16 bytes)
        buf.putInt(sh0 + 24, 1)           // sh_link → section 1 (strtab)

        // Section header 1: .strtab (type=3 SHT_STRTAB)
        val sh1 = shOff + 40
        buf.putInt(sh1 + 4, 3)            // sh_type = SHT_STRTAB
        buf.putInt(sh1 + 12, strOff)      // sh_offset
        buf.putInt(sh1 + 16, symNameBytes.size) // sh_size

        return arr
    }

    @Test fun androidX86LibcReadsTheSerialAt0x80() {
        assertEquals(0x80, LibcPropLayout.serialOffset(libc()))
    }

    @Test fun notElf32X86IsUnknown() {
        assertNull(LibcPropLayout.serialOffset(ByteArray(0)))
        assertNull(LibcPropLayout.serialOffset(ByteArray(4096)))
        val arm = libc().also { it[18] = 40 }
        assertNull(LibcPropLayout.serialOffset(arm))
    }

    @Test fun treeWithoutLibcKeepsTheClassicLayout() {
        val root = Files.createTempDirectory("libcprop").toFile()
        assertEquals(LibcPropLayout.CLASSIC_NAME_MAX, LibcPropLayout.nameMaxFor(root))
        File(root, "system/lib").mkdirs()
        File(root, "system/lib/libc.so").writeBytes(libc())
        assertEquals(0x80, LibcPropLayout.nameMaxFor(root))
    }

    /** what __system_property_find_compat + read_compat do: TOC at 0x20, serial at [serial], value after it */
    private fun compatGet(f: File, serial: Int, name: String): String? {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until b.getInt(0)) {
            val e = b.getInt(0x20 + i * 4)
            if ((e ushr 24) != name.length) continue
            val off = e and 0xffffff
            if (String(ByteArray(name.length) { b.get(off + it) }) != name) continue
            val len = b.getInt(off + serial) ushr 24
            assertTrue("length byte $len would overflow property_get's 92-byte buffer", len < 92)
            return String(ByteArray(len) { b.get(off + serial + 4 + it) })
        }
        return null
    }

    @Test fun areaFollowsTheDetectedLayout() {
        val f = File.createTempFile("props", ".area")
        PropArea.create(f, 22, 0x80).use { a ->
            for (i in 0 until 130) assertTrue(a.put("ro.test.key$i", "value$i"))
            assertTrue(a.put("ro.kernel.qemu", "1"))
        }
        assertEquals("1", compatGet(f, 0x80, "ro.kernel.qemu"))
        assertEquals("value77", compatGet(f, 0x80, "ro.test.key77"))
        PropArea.open(f)!!.use { a ->
            assertEquals("1", a.get("ro.kernel.qemu"))
            assertEquals(131, a.count)
            assertTrue(a.put("ro.kernel.qemu", "0"))
            assertEquals("0", a.get("ro.kernel.qemu"))
        }
        assertEquals("0", compatGet(f, 0x80, "ro.kernel.qemu"))
    }

    @Test fun classicAreaIsUnchanged() {
        val f = File.createTempFile("props", ".area")
        PropArea.create(f, 22).use { a -> assertTrue(a.put("ro.kernel.qemu", "1")) }
        assertEquals("1", compatGet(f, 32, "ro.kernel.qemu"))
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, b.getInt(PropArea.V1_LAYOUT_MARK_AT))
        assertNotNull(PropArea.open(f))
    }
}

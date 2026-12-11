package net.netvm.app.core.config

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class VmConfigTest {

    // ---------------------------------------------------------------- display

    @Test
    fun `display accepts sane geometry`() {
        val display = DisplaySpec(width = 1440, height = 3200, dpi = 560)
        assertThat(display.shortSide).isEqualTo(1440)
    }

    @Test
    fun `display rejects out-of-range geometry`() {
        assertThrows(IllegalArgumentException::class.java) { DisplaySpec(width = 10) }
        assertThrows(IllegalArgumentException::class.java) { DisplaySpec(height = 99_999) }
        assertThrows(IllegalArgumentException::class.java) { DisplaySpec(dpi = 10) }
        assertThrows(IllegalArgumentException::class.java) { DisplaySpec(dpi = 5000) }
    }

    // ---------------------------------------------------------------- resources

    @Test
    fun `resources reject impossible budgets`() {
        assertThrows(IllegalArgumentException::class.java) { ResourceAllocation(cpus = 0) }
        assertThrows(IllegalArgumentException::class.java) { ResourceAllocation(cpus = 999) }
        assertThrows(IllegalArgumentException::class.java) { ResourceAllocation(ramMb = 128) }
        assertThrows(IllegalArgumentException::class.java) { ResourceAllocation(diskMb = 1) }
    }

    // ---------------------------------------------------------------- adb

    @Test
    fun `adb rejects privileged ports`() {
        assertThrows(IllegalArgumentException::class.java) { AdbConfig(port = 80) }
        assertThrows(IllegalArgumentException::class.java) { AdbConfig(port = 70_000) }
        assertThat(AdbConfig(port = 5555).port).isEqualTo(5555)
    }

    // ---------------------------------------------------------------- identity

    @Test
    fun `identity rejects blank and multi-line values`() {
        assertThrows(IllegalArgumentException::class.java) { SystemIdentity(model = "") }
        assertThrows(IllegalArgumentException::class.java) {
            SystemIdentity(fingerprint = "line1\nline2")
        }
    }

    @Test
    fun `version info rejects an unknown build type`() {
        assertThrows(IllegalArgumentException::class.java) { VersionInfo(buildType = "nightly") }
        assertThat(VersionInfo(sdkInt = 26).sdkInt).isEqualTo(26)
        assertThrows(IllegalArgumentException::class.java) { VersionInfo(sdkInt = 10) }
    }

    // ---------------------------------------------------------------- system properties

    @Test
    fun `system property keys must look like real property names`() {
        assertThrows(IllegalArgumentException::class.java) {
            VmConfig(systemProperties = mapOf("bad key" to "value"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            VmConfig(systemProperties = mapOf("ro.ok" to "line1\nline2"))
        }
        // No dot at all: not a property namespace.
        assertThrows(IllegalArgumentException::class.java) {
            VmConfig(systemProperties = mapOf("nodot" to "value"))
        }
        // Empty segment.
        assertThrows(IllegalArgumentException::class.java) {
            VmConfig(systemProperties = mapOf("ro..model" to "value"))
        }
    }

    @Test
    fun `accepts well-formed system properties`() {
        val config = VmConfig(
            systemProperties = mapOf(
                "ro.product.model" to "Pixel 8",
                "ro.build.version.release" to "14",
                "persist.sys.locale" to "zh-CN",
            ),
        )
        assertThat(config.systemProperties).hasSize(3)
    }

    // ---------------------------------------------------------------- device mappings

    @Test
    fun `device mappings need absolute guest paths and unique targets`() {
        assertThrows(IllegalArgumentException::class.java) {
            VmConfig(deviceMappings = listOf(DeviceMapping(guestPath = "relative/path", hostPath = "/sdcard/x")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            VmConfig(
                deviceMappings = listOf(
                    DeviceMapping("/data", "/a"),
                    DeviceMapping("/data", "/b"),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            VmConfig(deviceMappings = List(VmConfig.MAX_DEVICE_MAPPINGS + 1) { DeviceMapping("/d$it", "/h$it") })
        }
    }

    // ---------------------------------------------------------------- engine coupling

    @Test
    fun `shared-kernel mode must not carry a virtual hardware budget`() {
        assertThrows(IllegalArgumentException::class.java) {
            VmConfig(engine = EngineMode.SHARED_KERNEL, resources = ResourceAllocation())
        }
    }

    @Test
    fun `shared-kernel mode is happy with no budget`() {
        val config = VmConfig(engine = EngineMode.SHARED_KERNEL, resources = null)

        assertThat(config.hasVirtualHardware).isFalse()
        assertThat(config.resources).isNull()
    }

    @Test
    fun `aemu mode carries a budget by default`() {
        val config = VmConfig(engine = EngineMode.AEMU)

        assertThat(config.hasVirtualHardware).isTrue()
        assertThat(config.resources).isNotNull()
    }

    // ---------------------------------------------------------------- serialisation round trip

    @Test
    fun `config round-trips through json`() {
        val original = VmConfig(
            engine = EngineMode.AEMU,
            display = DisplaySpec(1200, 2600, 480),
            resources = ResourceAllocation(cpus = 6, ramMb = 6144, diskMb = 32768),
            selinux = SelinuxMode.PERMISSIVE,
            adb = AdbConfig(enabled = true, networkAdb = true, port = 5599),
            identity = SystemIdentity(model = "Test Device"),
            version = VersionInfo(androidRelease = "15", sdkInt = 35),
            deviceMappings = listOf(DeviceMapping("/sdcard", "/storage/emulated/0", readOnly = true)),
            systemProperties = mapOf("ro.product.model" to "Test Device"),
        )

        val json = net.netvm.app.core.vm.FileVmRepository.DEFAULT_JSON
        val encoded = json.encodeToString(VmConfig.serializer(), original)
        val decoded = json.decodeFromString(VmConfig.serializer(), encoded)

        assertThat(decoded).isEqualTo(original)
    }
}

/* NETVM addition, 2026-12-12: the SELinux mode a machine is started with. GPL-3.0; see LICENSE. */
package app.aemu.core

/**
 * The SELinux mode the guest is told it runs in.
 *
 * The guest has no kernel of its own: its programs run on the phone's kernel (translated, or native for arm64), so there
 * is no policy to load and nothing that could really be enforced. What this steers is what the guest reads - the
 * `ro.boot.selinux` property and the `androidboot.selinux=` of the `/proc/cmdline` the shim shows it - which is exactly
 * what a boot loader's kernel command line would set. The engine itself is always in [DISABLED] (TreeFixer makes
 * libselinux report "disabled", there are no labels and no selinuxfs in the guest).
 */
enum class SelinuxMode(val id: String, val cmdline: String) {
    PERMISSIVE("permissive", "permissive"),
    ENFORCING("enforcing", "enforcing"),
    DISABLED("disabled", "disabled");

    companion object {
        val DEFAULT = PERMISSIVE
        fun parse(id: String?): SelinuxMode = entries.firstOrNull { it.id == id?.trim()?.lowercase() } ?: DEFAULT
    }
}

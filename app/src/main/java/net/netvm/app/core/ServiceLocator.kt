package net.netvm.app.core

import android.app.Application
import net.netvm.app.core.vm.FileVmRepository
import net.netvm.app.core.vm.VmManager
import net.netvm.app.core.vm.VmRepository
import java.io.File

/**
 * Process-wide wiring.
 *
 * NETVM deliberately has no dependency-injection framework: the object graph is a handful of
 * singletons deep and a framework would obscure more than it buys. Everything is reachable through
 * the properties here, and tests swap the whole graph with [install].
 */
object ServiceLocator {

    @Volatile
    private var instance: Graph? = null

    val vmRepository: VmRepository get() = graph().vmRepository
    val vmManager: VmManager get() = graph().vmManager

    fun init(application: Application) {
        install(Graph.create(application))
    }

    fun install(graph: Graph) {
        synchronized(this) { instance = graph }
    }

    fun reset() {
        synchronized(this) { instance = null }
    }

    private fun graph(): Graph = instance ?: error("ServiceLocator.init() has not been called")

    class Graph(val vmRepository: VmRepository) {
        /** Built lazily so a test can install a graph and then observe [vmManager] being created. */
        val vmManager: VmManager by lazy { VmManager(vmRepository) }

        companion object {
            fun create(application: Application): Graph =
                Graph(FileVmRepository(File(application.filesDir, "vms")))
        }
    }
}

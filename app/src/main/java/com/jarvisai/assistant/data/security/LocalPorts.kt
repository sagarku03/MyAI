package com.jarvisai.assistant.data.security

import java.util.concurrent.ConcurrentHashMap

/**
 * Loopback ports actually bound by Agentra's local servers on 127.0.0.1.
 * Tracked so sandboxed mini apps/plugins cannot probe or hit internal endpoints.
 */
object LocalPorts {
    private val ports = ConcurrentHashMap.newKeySet<Int>()

    fun add(port: Int) {
        if (port > 0) ports.add(port)
    }

    fun all(): Set<Int> = ports.toSet()
}

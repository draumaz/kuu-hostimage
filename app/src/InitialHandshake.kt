// SPDX-License-Identifier: Apache-2.0
package dev.kuu.hostimage

/** Delay the cable prompt only while the host first recognizes the new USB function. */
internal class InitialHandshake {
    private var startedAt: Long? = null
    private var recognized = false

    fun waiting(active: Boolean, connected: Boolean, nowMs: Long): Boolean {
        if (!active) {
            startedAt = null
            recognized = false
            return false
        }
        if (connected) recognized = true
        if (recognized) return false
        val start = startedAt ?: nowMs.also { startedAt = it }
        return nowMs - start < 2_000L
    }
}

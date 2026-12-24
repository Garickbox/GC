package com.garickbox.gc.core.control

import com.garickbox.gc.core.model.ControlCommand
import com.garickbox.gc.core.model.ModeConfig
import kotlinx.coroutines.CoroutineScope

/**
 * Contract for every cursor/command input mode (touchpad, gaze, voice, Bluetooth...).
 * Core overlay and accessibility injector never depend on concrete mode implementations.
 */
interface ControlSource {
    val id: String
    val title: String
    val description: String
    val requiresCamera: Boolean get() = false

    fun start(scope: CoroutineScope, config: ModeConfig, sink: (ControlCommand) -> Unit)
    fun updateConfig(config: ModeConfig) {}
    fun stop()
}

/**
 * Dynamic registry of available ControlSource implementations.
 * Adding Mode 3+ only requires calling register() — no core `when` branches needed.
 */
class ModeRegistry {
    private val sources = LinkedHashMap<String, ControlSource>()

    fun register(source: ControlSource) {
        sources[source.id] = source
    }

    fun all(): List<ControlSource> = sources.values.toList()

    fun get(id: String): ControlSource? = sources[id]

    fun default(): ControlSource? = sources.values.firstOrNull()
}

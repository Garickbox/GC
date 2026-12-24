package com.garickbox.gc.feature.mode3

import com.garickbox.gc.core.control.ControlSource
import com.garickbox.gc.core.model.ControlCommand
import com.garickbox.gc.core.model.ModeConfig
import kotlinx.coroutines.CoroutineScope

/**
 * Mode 3 extension template (voice commands, Bluetooth HID gamepad, switch control, etc.).
 * Registered in ModeRegistry without touching OverlayRenderer or GestureInjector.
 */
class ExternalStubControlSource : ControlSource {
    override val id: String = "mode3_external"
    override val title: String = "Режим 3 · Голос / Внешний пульт"
    override val description: String = "Заготовка расширения в ModeRegistry (без переписывания ядра)."

    override fun start(scope: CoroutineScope, config: ModeConfig, sink: (ControlCommand) -> Unit) = Unit
    override fun stop() = Unit
}

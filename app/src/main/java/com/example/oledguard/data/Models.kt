package com.example.oledguard.data

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class OverlayElement(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Element",
    val xPercent: Float = 0.85f,
    val yPercent: Float = 0.35f,
    val widthPercent: Float = 0.08f,
    val heightPercent: Float = 0.08f,
    val cornerRadiusDp: Float = 12f,
    val opacity: Float = 0.85f,
    val color: Long = 0xFF000000
)

@Serializable
data class AppConfig(
    val packageName: String,
    val label: String = "",
    val enabled: Boolean = true,
    val globalOpacity: Float = 1f,
    val elements: List<OverlayElement> = emptyList()
)

@Serializable
data class AppState(
    val globalEnabled: Boolean = false,
    val apps: Map<String, AppConfig> = emptyMap(),
    val hideOnKeyboard: Boolean = true,
    val compatibilityMode: Boolean = false
)

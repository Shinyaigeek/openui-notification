package dev.shinyaigeek.openui.notification.sample

import dev.shinyaigeek.openui.notification.runtime.Interaction

fun probe(): String = listOf(Interaction.SetView("root", "x")).joinToString { it.encode() }

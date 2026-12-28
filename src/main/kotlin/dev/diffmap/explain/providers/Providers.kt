package dev.diffmap.explain.providers

import dev.diffmap.explain.ExplanationProvider

/** The tools a developer can choose from. A new one only needs a line here. */
val PROVIDERS: List<ExplanationProvider> = listOf(CopilotProvider(), ClaudeCodeProvider(), CodexProvider(), CustomCommandProvider())

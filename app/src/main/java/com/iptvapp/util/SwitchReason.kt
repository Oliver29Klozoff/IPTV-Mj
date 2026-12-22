package com.iptvapp.util

/**
 * The plain-language line kept in the player's info bar after an automatic switch. It says only
 * what MKTV saw (the stream stopped, or kept stalling), never a guessed cause, and never a stream
 * address or login: the provider's own nickname, or "another copy".
 */
object SwitchReason {
    fun failed(provider: String): String = "Switched to ${label(provider)} because the previous source stopped playing."

    fun stalled(provider: String): String = "Switched to ${label(provider)} because the previous source kept stalling."

    private fun label(provider: String): String {
        val p = provider.trim()
        if (p.isEmpty() || SmartChannels.exposesCredential(p) || p.contains("://")) return "another copy"
        return p
    }
}

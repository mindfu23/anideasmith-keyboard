// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

/**
 * Where speech may be recognised. Replaced the "Prefer on-device recognition" switch on
 * 2026-11-28, because that switch could not promise what its name suggested: a chosen engine
 * overrode it, and a missing language model fell through to the engine's servers unannounced.
 *
 * Automatic punctuation follows from this, not alongside it: Google's engine formats only when
 * on-device is asked for, so AUTO cannot punctuate, and PREFER_ON_DEVICE loses it after falling
 * back, since the fallback must stop asking for on-device or it would only fail again.
 */
enum class RecognitionMode(val prefValue: String) {
    // declaration order is the order the settings list shows them in: the default first
    /** On-device first; once to the chosen engine, or the system default, if that fails. */
    PREFER_ON_DEVICE("prefer_on_device"),
    /** The system's on-device recogniser and nothing else; no fallback, no chosen engine. */
    ON_DEVICE_ONLY("on_device_only"),
    /** The chosen engine, or the system default, deciding for itself. */
    AUTO("auto");

    /** Whether speech may ever reach an engine that is not the on-device one. */
    val mayGoOnline get() = this != ON_DEVICE_ONLY
    /** Whether on-device recognition is tried, and so whether automatic punctuation can work. */
    val asksOnDevice get() = this != AUTO
    /** Whether the chosen engine is ever used. */
    val usesChosenEngine get() = this != ON_DEVICE_ONLY

    companion object {
        fun parse(stored: String?): RecognitionMode =
            entries.firstOrNull { it.prefValue == stored } ?: PREFER_ON_DEVICE
        /** The old switch: on (its default) was what PREFER_ON_DEVICE does, off was AUTO. */
        fun fromOldSwitch(preferOffline: Boolean) = if (preferOffline) PREFER_ON_DEVICE else AUTO
    }
}

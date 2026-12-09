package com.carautohotspot.app.hotspot

/**
 * Pure-Kotlin decision engine for Hotspot tile label extraction, keyword resolution,
 * and Calibration Wizard verification (positive & negative cases).
 */
object CalibrationValidator {

    val INVALID_STATE_WORDS = setOf(
        "on", "off", "activat", "dezactivat", "pornit", "oprit", "active", "inactive"
    )

    val FALLBACK_KEYWORDS = listOf(
        "Personal hotspot",
        "Hotspot personal",
        "Mobile Hotspot",
        "Wi-Fi hotspot",
        "Hotspot portabil",
        "Hotspot"
    )

    const val DEFAULT_BUTTON_NAME = "Personal hotspot"

    /**
     * Extracts the best human-readable tile label from Accessibility node metadata,
     * ignoring transient ON/OFF state text (e.g. ColorOS 16 Switch.text = "On"/"Off").
     */
    fun extractBestTileLabel(
        contentDesc: String?,
        directText: String?,
        siblingTexts: List<String> = emptyList()
    ): String {
        val desc = contentDesc?.trim().orEmpty()
        if (desc.isNotEmpty()) {
            val cleaned = desc.substringBefore(",").trim()
            if (cleaned.isNotEmpty() && cleaned.lowercase() !in INVALID_STATE_WORDS) {
                return cleaned
            }
        }

        val text = directText?.trim().orEmpty()
        if (text.isNotEmpty() && text.lowercase() !in INVALID_STATE_WORDS) {
            return text
        }

        for (s in siblingTexts) {
            val cleaned = s.trim()
            if (cleaned.isNotEmpty() && cleaned.lowercase() !in INVALID_STATE_WORDS) {
                return cleaned
            }
        }
        return ""
    }

    /**
     * Returns the exact search keywords to use for matching the Hotspot tile.
     * When the user has configured a specific button name (e.g. "Personal hotspot" or "Calculator"),
     * ONLY that label is searched so a misconfigured button never silently matches a different tile.
     */
    fun resolveSearchKeywords(configuredName: String?): List<String> {
        val cleaned = configuredName?.trim().orEmpty()
        if (cleaned.isNotEmpty() && cleaned.lowercase() !in INVALID_STATE_WORDS) {
            return listOf(cleaned)
        }
        return FALLBACK_KEYWORDS
    }

    sealed class FirstToggleOutcome {
        data class Success(
            val isNowOn: Boolean,
            val onSignature: String,
            val offSignature: String
        ) : FirstToggleOutcome()

        data object RetryWithGesture : FirstToggleOutcome()

        data class Failure(val reason: String) : FirstToggleOutcome()
    }

    /**
     * Validates the first toggle during Calibration:
     * - Rejects buttons that launch an app and dismiss Quick Settings (e.g. Calculator).
     * - Rejects non-hotspot tiles where the real Hotspot state did NOT change (e.g. Flashlight, Bluetooth).
     * - Requests gesture retry when ACTION_CLICK produced zero UI and zero network change.
     */
    fun evaluateFirstToggle(
        buttonName: String,
        initialHotspotOn: Boolean?,
        afterHotspotOn: Boolean?,
        initialSig: String,
        afterSig: String?,
        updatedNodeFound: Boolean,
        inferredUiOn: Boolean?,
        usedGesture: Boolean,
        canTryGesture: Boolean
    ): FirstToggleOutcome {
        val netChanged = initialHotspotOn != null && afterHotspotOn != null && afterHotspotOn != initialHotspotOn
        val sigChanged = afterSig != null && afterSig != initialSig

        // Case 1: Tapping the tile closed Quick Settings / opened another app (e.g. Calculator)
        if (!updatedNodeFound && !netChanged) {
            return FirstToggleOutcome.Failure(
                "'$buttonName' closed Quick Settings instead of toggling Mobile Hotspot. Pick your Personal Hotspot tile."
            )
        }

        // Case 2: Tile stayed in Quick Settings, UI changed or stayed, but real Hotspot state did NOT change
        if (initialHotspotOn != null && afterHotspotOn != null && !netChanged) {
            if (!sigChanged && !usedGesture && canTryGesture) {
                return FirstToggleOutcome.RetryWithGesture
            }
            return FirstToggleOutcome.Failure(
                "'$buttonName' did not toggle Mobile Hotspot (hotspot stayed ${if (afterHotspotOn) "ON" else "OFF"}). Pick your Personal Hotspot tile."
            )
        }

        // Case 3: Hotspot state checker unavailable -> fall back to UI signature change
        if (!sigChanged && !netChanged) {
            if (!usedGesture && canTryGesture) {
                return FirstToggleOutcome.RetryWithGesture
            }
            return FirstToggleOutcome.Failure(
                "Tapped '$buttonName' but its state did not change."
            )
        }

        val isNowOn = afterHotspotOn ?: inferredUiOn ?: true
        val effectiveAfterSig = afterSig ?: initialSig
        val onSig = if (isNowOn) effectiveAfterSig else initialSig
        val offSig = if (isNowOn) initialSig else effectiveAfterSig
        return FirstToggleOutcome.Success(
            isNowOn = isNowOn,
            onSignature = onSig,
            offSignature = offSig
        )
    }

    /**
     * Validates the second (restore-OFF) toggle during Calibration.
     */
    fun evaluateRestoreOff(
        buttonName: String,
        afterRestoreHotspotOn: Boolean?,
        expectedOffSig: String,
        finalSig: String?
    ): String? {
        if (afterRestoreHotspotOn == true) {
            return "'$buttonName' turned Hotspot ON but failed to turn it back OFF."
        }
        if (afterRestoreHotspotOn == null && finalSig != null && finalSig != expectedOffSig) {
            return "'$buttonName' did not return to its OFF state."
        }
        return null
    }
}

package com.carautohotspot.app.hotspot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationValidatorTest {

    // -------------------------------------------------------------------------
    // POSITIVE TESTS
    // -------------------------------------------------------------------------

    @Test
    fun extractBestTileLabel_colorOsSwitch_prefersContentDescriptionOverOnOffText() {
        val label = CalibrationValidator.extractBestTileLabel(
            contentDesc = "Personal hotspot",
            directText = "Off",
            siblingTexts = listOf("Off", "Personal hotspot")
        )
        assertEquals("Personal hotspot", label)
    }

    @Test
    fun extractBestTileLabel_commaSeparatedContentDesc_stripsStateSuffix() {
        val label = CalibrationValidator.extractBestTileLabel(
            contentDesc = "Hotspot personal, Dezactivat",
            directText = "On",
            siblingTexts = emptyList()
        )
        assertEquals("Hotspot personal", label)
    }

    @Test
    fun resolveSearchKeywords_returnsOnlyConfiguredButtonName() {
        val keywords = CalibrationValidator.resolveSearchKeywords("Personal hotspot")
        assertEquals(listOf("Personal hotspot"), keywords)
    }

    @Test
    fun evaluateFirstToggle_positive_realHotspotTurnedOn_succeeds() {
        val outcome = CalibrationValidator.evaluateFirstToggle(
            buttonName = "Personal hotspot",
            initialHotspotOn = false,
            afterHotspotOn = true,
            initialSig = "chk=false|sel=false|st=|cd=Personal hotspot|tx=Off",
            afterSig = "chk=true|sel=false|st=|cd=Personal hotspot|tx=On",
            updatedNodeFound = true,
            inferredUiOn = true,
            usedGesture = false,
            canTryGesture = true
        )

        assertTrue("Expected Success but got $outcome", outcome is CalibrationValidator.FirstToggleOutcome.Success)
        val success = outcome as CalibrationValidator.FirstToggleOutcome.Success
        assertTrue(success.isNowOn)
        assertEquals("chk=true|sel=false|st=|cd=Personal hotspot|tx=On", success.onSignature)
        assertEquals("chk=false|sel=false|st=|cd=Personal hotspot|tx=Off", success.offSignature)
    }

    @Test
    fun evaluateRestoreOff_positive_hotspotTurnedBackOff_returnsNullNoError() {
        val err = CalibrationValidator.evaluateRestoreOff(
            buttonName = "Personal hotspot",
            afterRestoreHotspotOn = false,
            expectedOffSig = "chk=false|tx=Off",
            finalSig = "chk=false|tx=Off"
        )
        assertNull(err)
    }

    // -------------------------------------------------------------------------
    // NEGATIVE TESTS (including Bogdan's exact Calculator scenario!)
    // -------------------------------------------------------------------------

    @Test
    fun negative_calculatorTile_closesQuickSettings_calibrationMustFail() {
        val outcome = CalibrationValidator.evaluateFirstToggle(
            buttonName = "Calculator",
            initialHotspotOn = false,
            afterHotspotOn = false,
            initialSig = "chk=false|cd=Calculator|tx=Calculator",
            afterSig = null,
            updatedNodeFound = false,
            inferredUiOn = null,
            usedGesture = false,
            canTryGesture = true
        )

        assertTrue("Expected Failure for Calculator but got $outcome", outcome is CalibrationValidator.FirstToggleOutcome.Failure)
        val fail = outcome as CalibrationValidator.FirstToggleOutcome.Failure
        assertTrue(fail.reason.contains("Calculator"))
        assertTrue(fail.reason.contains("closed Quick Settings"))
    }

    @Test
    fun negative_flashlightOrNonHotspotTile_uiChangesButHotspotStaysOff_calibrationMustFail() {
        val outcome = CalibrationValidator.evaluateFirstToggle(
            buttonName = "Flashlight",
            initialHotspotOn = false,
            afterHotspotOn = false,
            initialSig = "chk=false|cd=Flashlight|tx=Off",
            afterSig = "chk=true|cd=Flashlight|tx=On",
            updatedNodeFound = true,
            inferredUiOn = true,
            usedGesture = false,
            canTryGesture = true
        )

        assertTrue("Expected Failure for Flashlight but got $outcome", outcome is CalibrationValidator.FirstToggleOutcome.Failure)
        val fail = outcome as CalibrationValidator.FirstToggleOutcome.Failure
        assertTrue(fail.reason.contains("did not toggle Mobile Hotspot"))
    }

    @Test
    fun negative_configuredCalculator_neverSilentlyFallsBackToPersonalHotspot() {
        val keywords = CalibrationValidator.resolveSearchKeywords("Calculator")
        assertEquals(listOf("Calculator"), keywords)
        assertTrue(keywords.none { it.contains("hotspot", ignoreCase = true) })
    }

    @Test
    fun negative_stateOnlyWordOnOrOff_isRejectedByLabelExtractor() {
        val label = CalibrationValidator.extractBestTileLabel(
            contentDesc = "On",
            directText = "Off",
            siblingTexts = listOf("Activat", "Dezactivat")
        )
        assertEquals("", label)
    }

    @Test
    fun negative_actionClickIgnoredByColorOs_requestsGestureRetryFirst() {
        val outcome = CalibrationValidator.evaluateFirstToggle(
            buttonName = "Personal hotspot",
            initialHotspotOn = false,
            afterHotspotOn = false,
            initialSig = "chk=false|tx=Off",
            afterSig = "chk=false|tx=Off",
            updatedNodeFound = true,
            inferredUiOn = false,
            usedGesture = false,
            canTryGesture = true
        )

        assertTrue(
            "Expected RetryWithGesture when ACTION_CLICK had no effect, got $outcome",
            outcome is CalibrationValidator.FirstToggleOutcome.RetryWithGesture
        )
    }

    @Test
    fun negative_restoreOffFails_hotspotRemainsOn_returnsError() {
        val err = CalibrationValidator.evaluateRestoreOff(
            buttonName = "Personal hotspot",
            afterRestoreHotspotOn = true,
            expectedOffSig = "chk=false|tx=Off",
            finalSig = "chk=true|tx=On"
        )
        assertTrue(err != null && err.contains("failed to turn it back OFF"))
    }
}

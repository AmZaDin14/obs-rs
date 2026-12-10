package id.my.amzadin14.obs.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.obs_core.ConnectionStatus

class HeaderAndSettingsTest {
    @Test
    fun resolveConnectionButtonPresentationMapsAllFiveStates() {
        val connected = resolveConnectionButtonPresentation(ConnectionStatus.CONNECTED)
        assertEquals("Connected", connected.tooltipText)
        assertEquals("Connection status: Connected", connected.contentDescription)
        assertEquals(ConnectionButtonTone.Connected, connected.tone)
        assertFalse(connected.showProgress)

        val connecting = resolveConnectionButtonPresentation(ConnectionStatus.CONNECTING)
        assertEquals("Connecting", connecting.tooltipText)
        assertEquals("Connection status: Connecting", connecting.contentDescription)
        assertEquals(ConnectionButtonTone.Warning, connecting.tone)
        assertTrue(connecting.showProgress)

        val reconnecting = resolveConnectionButtonPresentation(ConnectionStatus.RECONNECTING)
        assertEquals("Reconnecting", reconnecting.tooltipText)
        assertEquals("Connection status: Reconnecting", reconnecting.contentDescription)
        assertEquals(ConnectionButtonTone.Warning, reconnecting.tone)
        assertTrue(reconnecting.showProgress)

        val authFailed = resolveConnectionButtonPresentation(ConnectionStatus.AUTH_FAILED)
        assertEquals("Authentication failed", authFailed.tooltipText)
        assertEquals("Connection status: Authentication failed", authFailed.contentDescription)
        assertEquals(ConnectionButtonTone.Error, authFailed.tone)
        assertFalse(authFailed.showProgress)

        val disconnected = resolveConnectionButtonPresentation(ConnectionStatus.DISCONNECTED)
        assertEquals("Disconnected", disconnected.tooltipText)
        assertEquals("Connection status: Disconnected", disconnected.contentDescription)
        assertEquals(ConnectionButtonTone.Disconnected, disconnected.tone)
        assertFalse(disconnected.showProgress)
    }

    @Test
    fun resolveStudioModeSettingStateReflectsConnectionAndMode() {
        val connectedEnabled = resolveStudioModeSettingState(
            isConnected = true,
            studioModeEnabled = true,
        )
        assertTrue(connectedEnabled.enabled)
        assertTrue(connectedEnabled.checked)
        assertEquals("Stage Preview Scene before TAKE", connectedEnabled.helperText)

        val connectedDisabled = resolveStudioModeSettingState(
            isConnected = true,
            studioModeEnabled = false,
        )
        assertTrue(connectedDisabled.enabled)
        assertFalse(connectedDisabled.checked)
        assertEquals("Stage Preview Scene before TAKE", connectedDisabled.helperText)

        val disconnected = resolveStudioModeSettingState(
            isConnected = false,
            studioModeEnabled = true,
        )
        assertFalse(disconnected.enabled)
        assertFalse(disconnected.checked)
        assertEquals("Connect to OBS Studio to toggle Studio Mode.", disconnected.helperText)
    }
}

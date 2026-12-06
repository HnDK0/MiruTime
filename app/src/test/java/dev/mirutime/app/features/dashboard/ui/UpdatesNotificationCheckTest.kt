package dev.mirutime.app.features.dashboard.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// A library-update notification is the only path that starts a check on open,
// and a check already running must not be duplicated.
class UpdatesNotificationCheckTest {

    @Test
    fun `notification open starts one check`() {
        assertTrue(startsNotificationCheck(openFromNotification = true, refreshing = false))
    }

    @Test
    fun `plain screen open never checks`() {
        assertFalse(startsNotificationCheck(openFromNotification = false, refreshing = false))
        assertFalse(startsNotificationCheck(openFromNotification = false, refreshing = true))
    }

    @Test
    fun `a run already in flight is not duplicated`() {
        assertFalse(startsNotificationCheck(openFromNotification = true, refreshing = true))
    }
}

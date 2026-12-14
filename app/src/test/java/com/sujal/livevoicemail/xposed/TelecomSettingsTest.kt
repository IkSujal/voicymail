package com.sujal.livevoicemail.xposed

import com.sujal.livevoicemail.Options
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test

class TelecomSettingsTest {
    @Test fun appCommitOverridesStaleBootPreferences() {
        val settings = TelecomSettings { Options(true, 30) }
        assertEquals(Duration.ofSeconds(30), settings.current?.duration)
        settings.update(Options(true, 16))
        assertEquals(Duration.ofSeconds(16), settings.current?.duration)
        settings.update(Options(false, 16))
        assertNull(settings.current?.duration)
    }

    @Test fun unavailablePreferencesDoNotOverrideTelecomOrALaterCommit() {
        val settings = TelecomSettings { null }
        assertNull(settings.current)
        settings.update(Options(true, 16))
        assertEquals(Duration.ofSeconds(16), settings.current?.duration)
    }

    @Test fun everySliderValueIsExactAndInvalidUpdatesAreIgnored() {
        val settings = TelecomSettings { null }
        for (seconds in 5L..30L) {
            settings.update(Options(true, seconds))
            settings.update(Options(false, -1))
            settings.update(Options(true, 31))
            assertEquals(Duration.ofSeconds(seconds), settings.current?.duration)
        }
    }
}

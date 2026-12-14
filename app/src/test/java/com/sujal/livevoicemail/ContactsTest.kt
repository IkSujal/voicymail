package com.sujal.livevoicemail

import org.junit.Assert.assertEquals
import org.junit.Test

class ContactsTest {
    @Test fun savedContactTakesPriorityAndMissingDataFallsBack() {
        assertEquals("Mira", callerName(" Mira ", "Carrier", "123"))
        assertEquals("Carrier", callerName(null, "Carrier", "123"))
        assertEquals("123", callerName(" ", null, "123"))
        assertEquals("Unknown caller", callerName(null, "", ""))
    }
}

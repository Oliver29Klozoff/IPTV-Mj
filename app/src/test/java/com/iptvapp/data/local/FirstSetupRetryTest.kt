package com.iptvapp.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FirstSetupRetryTest {

    @Test
    fun aDownloadThatWorksFinishesSetup() {
        assertNull(FirstSetupRetry.next(failed = false, triesBefore = 0))
        assertNull(FirstSetupRetry.next(failed = false, triesBefore = 2))
    }

    @Test
    fun aFailureIsTriedAgainAtTheNextLaunch() {
        assertEquals(1, FirstSetupRetry.next(failed = true, triesBefore = 0))
        assertEquals(2, FirstSetupRetry.next(failed = true, triesBefore = 1))
    }

    @Test
    fun aProviderThatAlwaysFailsIsNotAskedForever() {
        var tries: Int? = 0
        var launches = 0
        while (tries != null) { tries = FirstSetupRetry.next(failed = true, triesBefore = tries); launches++ }
        assertEquals(FirstSetupRetry.MAX_TRIES, launches)
        assertNull(FirstSetupRetry.next(failed = true, triesBefore = 99))
    }
}

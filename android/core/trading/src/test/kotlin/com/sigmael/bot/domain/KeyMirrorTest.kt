package com.sigmael.bot.domain

import com.sigmael.bot.domain.KeyMirror.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyMirrorTest {
    @Test fun keysSavedBeforeTheVaultMoveIntoIt() = assertEquals(Action.TO_VAULT, KeyMirror.decide(null, "a", null))
    @Test fun aVaultSaveReachesTheTrader() = assertEquals(Action.TO_PHONE, KeyMirror.decide("b", "a", "a"))
    @Test fun aVaultRemovalReachesTheTrader() = assertEquals(Action.TO_PHONE, KeyMirror.decide(null, "a", "a"))
    @Test fun aRemovalInTheTraderReachesTheVault() = assertEquals(Action.TO_VAULT, KeyMirror.decide("a", null, "a"))
    @Test fun matchingCopiesAreLeftAlone() = assertEquals(Action.NONE, KeyMirror.decide("a", "a", null))
}

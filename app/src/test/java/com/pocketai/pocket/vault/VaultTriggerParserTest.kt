package com.pocketai.pocket.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VaultTriggerParserTest {

    @Test
    fun findsMarkerAfterNarrationOrWhitespace() {
        assertEquals(
            "TRIGGER_VAULT_FILL:work",
            VaultTriggerParser.extract("opening the vault flow.\n  TRIGGER_VAULT_FILL:work  \n"),
        )
        assertEquals(
            "TRIGGER_VAULT_RETRIEVE:mail|first pet?",
            VaultTriggerParser.extract("TRIGGER_VAULT_RETRIEVE:mail|first pet?"),
        )
    }

    @Test
    fun ignoresOrdinaryChatAndActionLines() {
        assertNull(VaultTriggerParser.extract("the vault is locked"))
        assertNull(VaultTriggerParser.extract("ACTION: OPEN_APP Vault"))
        assertNull(VaultTriggerParser.extract("I can't do that in chat."))
    }
}

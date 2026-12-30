package io.provenance.explorer.domain.entities

import com.fasterxml.jackson.module.kotlin.readValue
import io.provenance.explorer.OBJECT_MAPPER
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NftOwnersJsonTest {

    @Test
    fun `address only containment document`() {
        val owners: List<Map<String, String>> =
            OBJECT_MAPPER.readValue(NftScopeRecord.nftOwnersJson("tp1abc"))
        assertEquals(listOf(mapOf("address" to "tp1abc")), owners)
    }

    @Test
    fun `role and address containment document`() {
        val owners: List<Map<String, String>> =
            OBJECT_MAPPER.readValue(NftScopeRecord.nftOwnersJson("tp1abc", "PARTY_TYPE_ORIGINATOR"))
        assertEquals(listOf(mapOf("role" to "PARTY_TYPE_ORIGINATOR", "address" to "tp1abc")), owners)
    }

    @Test
    fun `quotes backslashes and newlines stay inside the address value`() {
        val hostile = "tp1\" , \"role\": \"PARTY_TYPE_CONTROLLER\", \"address\": \"x' AND pg_sleep(2) --\\\n"
        val owners: List<Map<String, String>> =
            OBJECT_MAPPER.readValue(NftScopeRecord.nftOwnersJson(hostile, "PARTY_TYPE_ORIGINATOR"))
        assertEquals(1, owners.size)
        assertEquals(hostile, owners.first()["address"])
        assertEquals("PARTY_TYPE_ORIGINATOR", owners.first()["role"])
        assertEquals(2, owners.first().size)
    }
}

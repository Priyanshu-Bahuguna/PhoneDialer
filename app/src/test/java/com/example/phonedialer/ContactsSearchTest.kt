package com.example.phonedialer

import org.junit.Assert.assertEquals
import org.junit.Test

class ContactsSearchTest {

    private val sampleContacts = listOf(
        Contact("Arya nada", "123"),
        Contact("Sushant Cham", "456"),
        Contact("Bill Gates", "789"),
        Contact("Mark Rustle", "012"),
        Contact("Sunil Chaddha", "345"),
        Contact("Kumar Sanu", "678"),
        Contact("Aryavrat Narayan", "901"),
        Contact("Bobby Gamson", "234"),
        Contact("Raj Kumar Hiroshi", "567")
    )

    @Test
    fun testExactFirstNamePriority() {
        val filtered = SearchUtils.filterContacts(sampleContacts, "Kumar")
        assertEquals("Kumar Sanu", filtered[0].name)
        assertEquals("Raj Kumar Hiroshi", filtered[1].name)
    }

    @Test
    fun testMultiWordPrefixSearch() {
        // "ar n" -> Arya nada, Aryavrat Narayan
        var filtered = SearchUtils.filterContacts(sampleContacts, "ar n")
        assertEquals(2, filtered.size)
        assertEquals("Arya nada", filtered[0].name)
        assertEquals("Aryavrat Narayan", filtered[1].name)

        // "ma ru" -> Mark Rustle
        filtered = SearchUtils.filterContacts(sampleContacts, "ma ru")
        assertEquals(1, filtered.size)
        assertEquals("Mark Rustle", filtered[0].name)
    }

    @Test
    fun testSubstringMatchFallback() {
        // "hiro" in "Raj Kumar Hiroshi"
        val filtered = SearchUtils.filterContacts(sampleContacts, "hiro")
        assertEquals(1, filtered.size)
        assertEquals("Raj Kumar Hiroshi", filtered[0].name)
    }
}

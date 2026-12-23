package com.example.pokemonscanner
import org.junit.Assert.*
import org.junit.Test
class CardNumbersTest {
    @Test fun prefixesAndDenominators() {
        assertEquals("TG05/TG30",CardNumbers.find("Artist  TG05 / TG30"))
        assertEquals("TG05",CardNumbers.numerator("TG05/TG30"))
    }
    @Test fun zeroesDoNotChangeNumericIdentity() {
        assertTrue(CardNumbers.equivalent("025/198","25"))
        assertFalse(CardNumbers.equivalent("TG05","GG05"))
    }
    @Test fun missingNumberIsEmpty() { assertEquals("",CardNumbers.find("No number")) }
}

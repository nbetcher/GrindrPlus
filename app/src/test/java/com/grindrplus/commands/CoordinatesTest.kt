package com.grindrplus.commands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinatesTest {
    @Test fun validCoordinate_acceptsRangeEdges() {
        assertTrue(isValidCoordinate(0.0, 0.0))
        assertTrue(isValidCoordinate(90.0, 180.0))
        assertTrue(isValidCoordinate(-90.0, -180.0))
    }

    @Test fun validCoordinate_rejectsOutOfRangeAndNonFinite() {
        assertFalse(isValidCoordinate(90.1, 0.0))
        assertFalse(isValidCoordinate(0.0, -180.5))
        assertFalse(isValidCoordinate(Double.NaN, 0.0))
        assertFalse(isValidCoordinate(0.0, Double.POSITIVE_INFINITY))
    }

    @Test fun parseCoordinates_readsLatLon() {
        assertEquals(37.7749 to -122.4194, parseCoordinates("37.7749,-122.4194"))
        assertEquals(1.5 to 2.5, parseCoordinates(" 1.5 , 2.5 "))
    }

    @Test fun parseCoordinates_rejectsBadInput() {
        assertNull(parseCoordinates("1.0"))
        assertNull(parseCoordinates("1.0,2.0,3.0"))
        assertNull(parseCoordinates("a,b"))
        assertNull(parseCoordinates("95,10"))
        assertNull(parseCoordinates("NaN,10"))
        assertNull(parseCoordinates(""))
    }

    @Test fun readCoordinates_readsEveryWrittenForm() {
        val place = CoordinateInput.Valid(37.7749, -122.4194)
        assertEquals(place, readCoordinates(listOf("37.7749,", "-122.4194")))
        assertEquals(place, readCoordinates(listOf("37.7749", "-122.4194")))
        assertEquals(place, readCoordinates(listOf("37.7749,-122.4194")))
        assertEquals(CoordinateInput.Valid(1.0, 2.0), readCoordinates(listOf("1", ",", "2")))
    }

    @Test fun readCoordinates_twoNumbersOutOfRange() {
        assertEquals(CoordinateInput.OutOfRange, readCoordinates(listOf("95,10")))
        assertEquals(CoordinateInput.OutOfRange, readCoordinates(listOf("10", "181")))
    }

    @Test fun readCoordinates_namesAreNotCoordinates() {
        for (words in listOf(
            listOf("Paris,France"),
            listOf("San", "Francisco,", "US"),
            listOf("New", "York"),
            listOf("52,52", "13,40"),
            listOf("52"),
            emptyList(),
        )) {
            assertEquals(CoordinateInput.NotCoordinates, readCoordinates(words))
        }
    }
}

package com.mobilemail.ui.messages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class DateSectionTest {

    private fun date(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): java.util.Date =
        Calendar.getInstance().apply {
            set(year, month, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.time

    @Test
    fun `section keys keep different years apart across the new year boundary`() {
        val lastDayOfOldYear = date(2024, Calendar.DECEMBER, 31, 23, 59)
        val firstDayOfNewYear = date(2025, Calendar.JANUARY, 1, 0, 1)

        assertEquals("2024-12-31", dateSectionKey(lastDayOfOldYear))
        assertEquals("2025-01-01", dateSectionKey(firstDayOfNewYear))
        assertNotEquals(dateSectionKey(lastDayOfOldYear), dateSectionKey(firstDayOfNewYear))
    }

    @Test
    fun `same month and day in different years have unique section keys`() {
        val oldYear = date(2023, Calendar.JANUARY, 1)
        val newYear = date(2024, Calendar.JANUARY, 1)

        assertNotEquals(dateSectionKey(oldYear), dateSectionKey(newYear))
        assertTrue(dateSectionKey(oldYear).startsWith("2023-"))
        assertTrue(dateSectionKey(newYear).startsWith("2024-"))
    }

    @Test
    fun `new year boundary labels the previous year day as yesterday`() {
        val now = date(2025, Calendar.JANUARY, 1, 10, 0)
        val previousDay = date(2024, Calendar.DECEMBER, 31, 23, 0)

        assertEquals("Сегодня", dateSectionLabel(date(2025, Calendar.JANUARY, 1, 9, 0), "Сегодня", "Вчера", now))
        assertEquals("Вчера", dateSectionLabel(previousDay, "Сегодня", "Вчера", now))
    }

    @Test
    fun `dates from another year keep their year in the label`() {
        val now = date(2025, Calendar.JANUARY, 2, 10, 0)
        val older = date(2024, Calendar.DECEMBER, 31, 23, 0)

        val label = dateSectionLabel(older, "Сегодня", "Вчера", now)

        assertNotEquals("Вчера", label)
        assertTrue(label.contains("2024"))
    }
}

package com.mobilemail.ui.messages

import com.mobilemail.domain.model.EmailAddress
import com.mobilemail.domain.model.MessageFlags
import com.mobilemail.domain.model.MessageListItem
import com.mobilemail.ui.common.mergeMessagePages
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.Date

class MessagePageMergeTest {

    @Test
    fun `merged pages after transfer completion have unique ids and monotonic date sections`() {
        val todayLater = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.time
        val todayEarlier = Date(todayLater.time - 60_000)
        val yesterday = Calendar.getInstance().apply {
            time = todayLater
            add(Calendar.DAY_OF_YEAR, -1)
        }.time
        val firstPage = listOf(
            message("m-today-1", todayLater),
            message("m-moved", yesterday)
        )
        val secondPage = listOf(
            message("m-today-2", todayEarlier),
            message("m-moved", yesterday)
        )

        val merged = mergeMessagePages(firstPage + secondPage)

        assertEquals(listOf("m-today-1", "m-today-2", "m-moved"), merged.map { it.id })
        assertEquals(merged.size, merged.map { it.id }.toSet().size)
        assertEquals(
            merged.map { it.date.time }.sortedDescending(),
            merged.map { it.date.time }
        )
        val labels = merged.map {
            dateSectionLabel(it.date, todayLabel = "Сегодня", yesterdayLabel = "Вчера")
        }
        val headers = labels.fold(mutableListOf<String>()) { result, label ->
            if (result.lastOrNull() != label) result += label
            result
        }
        assertEquals(headers.size, headers.toSet().size)
        val sectionKeys = headers.map { "section_$it" }
        assertEquals(sectionKeys.size, sectionKeys.toSet().size)
    }

    @Test
    fun `date section keys include year for same month and day`() {
        val may12ThisYear = Calendar.getInstance().apply {
            set(2024, Calendar.MAY, 12, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.time
        val may12PreviousYear = Calendar.getInstance().apply {
            set(2023, Calendar.MAY, 12, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.time
        val merged = mergeMessagePages(
            listOf(
                message("m-2024", may12ThisYear),
                message("m-2023", may12PreviousYear)
            )
        )

        val keys = merged.map { dateSectionKey(it.date) }

        assertEquals(2, merged.size)
        assertEquals(listOf("2024-05-12", "2023-05-12"), keys)
        assertEquals(keys.size, keys.toSet().size)
    }

    private fun message(id: String, date: Date) = MessageListItem(
        id = id,
        threadId = "thread-$id",
        from = EmailAddress(email = "sender@example.test"),
        subject = "Subject $id",
        snippet = "Snippet",
        date = date,
        flags = MessageFlags(unread = false),
        size = 10
    )
}

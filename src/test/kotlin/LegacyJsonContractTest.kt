package ru.alexbur.backend

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import ru.alexbur.backend.base.success.toSuccess
import ru.alexbur.backend.di.BaseModule
import ru.alexbur.backend.events.models.request.EventCreateRequest
import ru.alexbur.backend.history_weight.mappers.HistoryWeightMapper
import ru.alexbur.backend.history_weight.models.response.HistoryWeightsResponse
import ru.alexbur.backend.history_weight.service.HistoryWeight
import ru.alexbur.backend.history_weight.service.HistoryWeights
import java.sql.Timestamp
import java.time.LocalDateTime
import java.time.format.DateTimeParseException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class LegacyJsonContractTest {
    @Test
    fun eventRequestDecodesLeapDayTimestampsAndDefaultsToScheduled() {
        val request =
            BaseModule.json.decodeFromString<EventCreateRequest>(
                """
                {
                    "start_time": "2024-02-29 23:15:07",
                    "end_time": "2024-03-01 00:15:07",
                    "comment": "Интервальная тренировка",
                    "relationship_id": 42
                }
                """.trimIndent(),
            )

        assertEquals(LocalDateTime.of(2024, 2, 29, 23, 15, 7), request.startTime.toLocalDateTime())
        assertEquals(LocalDateTime.of(2024, 3, 1, 0, 15, 7), request.endTime.toLocalDateTime())
        assertEquals("Интервальная тренировка", request.comment)
        assertEquals(42L, request.relationshipId)
        assertFalse(request.isCancelled)
    }

    @Test
    fun eventRequestRejectsInvalidCalendarDatesAndTimezoneOffsets() {
        for (start in listOf("2025-02-29 23:15:07", "2024-02-29 23:15:07+03:00")) {
            assertFailsWith<DateTimeParseException>(start) {
                BaseModule.json.decodeFromString<EventCreateRequest>(
                    """
                    {
                        "start_time": "$start",
                        "end_time": "2024-03-01 00:15:07",
                        "comment": "Разминка",
                        "relationship_id": 42
                    }
                    """.trimIndent(),
                )
            }
        }
    }

    @Test
    fun historyWeightResponseKeepsGramsAndLocalTimestampInWireJson() {
        val weight =
            HistoryWeight(
                id = 17,
                weightGm = 68_450,
                date = Timestamp.valueOf("2024-02-29 08:09:10"),
                clientId = 42,
            )
        val response = HistoryWeightMapper().map(HistoryWeights(totalCount = 2, weights = listOf(weight)))
        val success = response.toSuccess(HistoryWeightsResponse.serializer())

        assertEquals(
            Json.parseToJsonElement(
                """
                {"data":{"total_count":2,"weights":[{"id":17,"weight_gm":68450,"date":"2024-02-29 08:09:10"}]}}
                """.trimIndent(),
            ),
            BaseModule.json.encodeToJsonElement(success),
        )
    }
}

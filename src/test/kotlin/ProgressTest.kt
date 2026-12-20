package ru.alexbur.backend

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProgressTest {
    @Test
    fun onlyClientsSeeTheirOwnProgressEvenWithoutATrainer() =
        postgresTest {
            api("GET /progress", null, status = 401)
            val denied = api("GET /progress", coach, status = 403)
            assertEquals("ROLE_FORBIDDEN", denied.getValue("code").jsonPrimitive.content)
            api("PUT /progress/weight/2024-01-02", coach, """{"tenths":670}""", status = 403)

            api("PUT /progress/weight/2024-01-02", otherClient, """{"tenths":670}""")
            val own = api("GET /progress?client_id=$otherClient", clientId)
            assertEquals(JsonNull, own.getValue("goal_tenths"))
            assertEquals(JsonPrimitive(0), own.getValue("workouts"))
            assertEquals(JsonArray(emptyList()), own.getValue("history"))
            assertEquals(1, api("GET /progress", otherClient).getValue("history").jsonArray.size)
        }

    @Test
    fun putReplacesInPlaceAndKeepsLegacyGramsAndDailyHistoryInSync() =
        postgresTest {
            val path = "PUT /progress/weight/2024-02-29"
            val first = api(path, clientId, """{"tenths":684}""")
            val id = number("SELECT id FROM history_weight WHERE client_id = $clientId")
            assertEquals(68_400L, number("SELECT weight_gm FROM history_weight WHERE id = $id"))
            assertEquals(first, api(path, clientId, """{"tenths":684}"""))
            api("PUT /progress/weight/2024-02-28", clientId, """{"tenths":690}""")
            val updated = api(path, clientId, """{"tenths":682}""")
            assertEquals(updated, api("GET /progress", clientId))
            assertEquals(
                Json.parseToJsonElement("""[{"date":"2024-02-28","tenths":690},{"date":"2024-02-29","tenths":682}]"""),
                updated.getValue("history"),
            )
            assertEquals(68_200L, number("SELECT weight_gm FROM history_weight WHERE id = $id"))
            val weights = api("GET /history-weight/$clientId", coach).getValue("weights").jsonArray
            assertEquals(JsonPrimitive(68_200), weights.first().jsonObject.getValue("weight_gm"))
            api("PUT /history-weight/$id", otherCoach, """{"weight_gm":68050}""", status = 403)
            api("PUT /history-weight/$id", coach, """{"weight_gm":0}""", status = 422)
            api("PUT /history-weight/$id", coach, """{"weight_gm":68050}""")
            val latest = api("GET /progress", clientId).getValue("history").jsonArray.last()
            assertEquals(JsonPrimitive(681), latest.jsonObject.getValue("tenths"))
            assertEquals(68_050L, number("SELECT weight_gm FROM history_weight WHERE id = $id"))
        }

    @Test
    fun workoutsCountIncludesPastRelationshipsAndExcludesOtherClientsCancelledAndFuture() =
        postgresTest {
            sql("UPDATE profile SET goal_tenths = 650 WHERE user_id = $clientId")
            sql(
                "INSERT INTO relationships (coach_id, client_id, is_deleted) VALUES ($otherCoach, $clientId, TRUE), ($coach, $otherClient, FALSE)",
            )
            val archived = number("SELECT id FROM relationships WHERE client_id = $clientId AND is_deleted")
            val other = number("SELECT id FROM relationships WHERE client_id = $otherClient")
            sql(
                """
            INSERT INTO events (relationship_id, start_time, end_time, is_cancelled) VALUES
                ($rel, now() - interval '5 days', now() - interval '4 days', FALSE),
                ($archived, now() - interval '7 days', now() - interval '6 days', FALSE),
                ($rel, now() - interval '3 days', now() - interval '2 days', TRUE),
                ($rel, now() + interval '1 day', now() + interval '2 days', FALSE),
                ($rel, now() - interval '1 hour', now() + interval '1 hour', FALSE),
                ($other, now() - interval '3 days', now() - interval '2 days', FALSE)
            """,
            )
            api("PUT /progress/weight/2024-02-28", clientId, """{"tenths":690}""")
            val result = api("PUT /progress/weight/2024-02-29", clientId, """{"tenths":684}""")
            assertEquals(JsonPrimitive(650), result.getValue("goal_tenths"))
            assertEquals(JsonPrimitive(2), result.getValue("workouts"))
            assertEquals(2, result.getValue("history").jsonArray.size)
        }

    @Test
    fun rejectsInvalidInputAndUsesProfileTimeZone() =
        postgresTest {
            val path = "PUT /progress/weight"
            val body = """{"tenths":684}"""
            val error = api("$path/2025-02-29", clientId, body, status = 400)
            assertEquals("INVALID_REQUEST", error.getValue("code").jsonPrimitive.content)
            for (invalid in listOf("{}", """{"tenths":"684"}""", """{"tenths":68.4}""")) {
                api("$path/2024-01-01", clientId, invalid, status = 400)
            }
            for (tenths in listOf(0, -1, 10000)) {
                val result = api("$path/2024-01-01", clientId, """{"tenths":$tenths}""", status = 422)
                assertEquals("INVALID_MEASUREMENT", result.getValue("code").jsonPrimitive.content)
                assertTrue(
                    result
                        .getValue("message")
                        .jsonPrimitive.content
                        .isNotBlank(),
                )
            }
            val zone = ZoneId.of("Pacific/Kiritimati")
            val day = LocalDate.now(zone)
            sql("UPDATE profile SET time_zone = 'Etc/GMT+12' WHERE user_id = $clientId")
            api("$path/$day", clientId, body, status = 422)
            assertEquals(0L, number("SELECT count(*) FROM history_weight WHERE client_id = $clientId"))
            sql("UPDATE profile SET time_zone = '$zone' WHERE user_id = $clientId")
            api("$path/$day", clientId, """{"tenths":1}""")
            api("$path/$day", clientId, """{"tenths":9999}""")
        }

    @Test
    fun concurrentWritesKeepExactlyOneDailyEntry() =
        postgresTest {
            coroutineScope {
                listOf(681, 682)
                    .map { tenths ->
                        async {
                            val result = api("PUT /progress/weight/2024-02-29", clientId, """{"tenths":$tenths}""")
                            val value =
                                result
                                    .getValue("history")
                                    .jsonArray
                                    .single()
                                    .jsonObject
                                    .getValue("tenths")
                            assertEquals(JsonPrimitive(tenths), value)
                        }
                    }.awaitAll()
            }
            assertEquals(1L, number("SELECT COUNT(*) FROM history_weight WHERE client_id = $clientId"))
        }
}

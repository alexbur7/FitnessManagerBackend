package ru.alexbur.backend

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import ru.alexbur.backend.events.appointmentDraft
import ru.alexbur.backend.mobile.ApiFailure
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CalendarTest {
    private val create = "POST /calendar/appointments/create"
    private val schedule = "POST /calendar/appointments"
    private val first = "2030-12-30"
    private val last = "2031-01-02"

    private fun draft(
        relationship: Long,
        time: String = "10:00",
        dates: List<String> = listOf(first),
        zone: String = "Europe/Moscow",
    ) = buildJsonObject {
        put("relationships_id", "rel-$relationship")
        put("dates", JsonArray(dates.map { JsonPrimitive(it) }))
        put("time_zone", zone)
        put("start_time", time)
        put("duration_minutes", 60)
        put("title", "  Бег  ")
    }.toString()

    private fun range(
        role: String,
        zone: String = "Europe/Moscow",
        start: String = first,
        end: String = last,
    ) = """{"role":"$role","time_zone":"$zone","start_date":"$start","end_date":"$end"}"""

    private fun JsonObject.value(key: String) = getValue(key).jsonPrimitive.content

    private fun JsonObject.rows(key: String) = getValue(key).jsonArray.map { it.jsonObject }

    @Test
    fun weekBoundariesAndTimeChanges() {
        fun parse(json: String) = appointmentDraft(Json.parseToJsonElement(json).jsonObject)
        val valid = parse(draft(1, "22:59", listOf(last, first)))
        assertEquals("Бег", valid.title)
        assertEquals(listOf(last, first), valid.dates)
        assertEquals(
            "2031-01-02T19:59:00Z",
            valid.events
                .first()
                .startTime
                .toInstant()
                .toString(),
        )
        for (invalid in listOf(
            draft(1, "23:00"),
            draft(1, "12:00:00"),
            draft(1, "24:00"),
            draft(1, dates = emptyList()),
            draft(1, dates = listOf(first, first)),
            draft(1, dates = listOf(first, "2031-01-06")),
            draft(1, dates = listOf("2030-02-29")),
            draft(1, zone = "Unknown/Zone"),
            draft(1, "02:30", listOf("2026-03-29"), "Europe/Berlin"),
            draft(1, "02:30", listOf("2026-10-25"), "Europe/Berlin"),
        )) {
            val error = assertFailsWith<ApiFailure> { parse(invalid) }
            assertEquals(422, error.status)
            assertEquals("INVALID_APPOINTMENT", error.code)
        }
    }

    @Test
    fun sameAppointmentsInBothCalendarsAndCards() =
        postgresTest {
            val batch = draft(rel, dates = listOf(last, first))
            val repeats =
                coroutineScope {
                    List(2) { async { api(create, coach, batch, "same-batch") } }.awaitAll()
                }
            assertEquals(repeats.first(), repeats.last())
            val result = repeats.first()
            val ids = result.getValue("appointment_ids").jsonArray
            assertEquals(2, ids.distinct().size)
            assertEquals("rel-$rel", result.value("relationships_id"))
            assertEquals(listOf(last, first), result.getValue("dates").jsonArray.map { it.jsonPrimitive.content })
            assertEquals("IDEMPOTENCY_CONFLICT", api(create, coach, draft(rel), "same-batch", 409).value("code"))

            val byTrainer = api(schedule, coach, range("trainer")).rows("appointments")
            val byClient = api(schedule, clientId, range("client")).rows("appointments")
            assertEquals(byTrainer, byClient)
            assertEquals(ids.reversed(), byClient.map { it["id"] })
            val item = byTrainer.first()
            assertEquals("Бег", item.value("title"))
            assertEquals("30", item.value("day_number"))
            assertEquals("11:00", item.value("duration"))
            assertTrue(item.value("client_name").isNotBlank())
            assertTrue(item.value("trainer_name").isNotBlank())
            assertEquals("07:00", api(schedule, clientId, range("client", "UTC")).rows("appointments").first().value("time"))

            val coachPath = "GET /relationships/clients/rel-$rel/trainings"
            val clientPath = "GET /relationships/trainers/rel-$rel/trainings"
            val day = api("$coachPath?date=$first", coach).rows("trainings").single()
            assertEquals(day, api("$clientPath?date=$first", clientId).rows("trainings").single())
            assertEquals(item["id"], day["id"])
            assertEquals("10:00", day.value("start_time"))
            assertEquals("11:00", day.value("end_time"))
            assertEquals("60", day.value("duration_minutes"))
            assertEquals("SOON", day.value("status"))
            assertTrue(api("$coachPath?date=2030-12-31", coach).rows("trainings").isEmpty())
            assertEquals("INVALID_DATE", api(coachPath, coach, status = 400).value("code"))
            for ((path, outsider) in listOf(coachPath to otherCoach, clientPath to otherClient)) {
                assertEquals("RELATIONSHIP_NOT_FOUND", api("$path?date=$first", outsider, status = 400).value("code"))
            }
            sql("UPDATE relationships SET is_deleted = TRUE WHERE id = $rel")
            assertTrue(api(schedule, coach, range("trainer")).rows("appointments").isEmpty())
            assertEquals("RELATIONSHIP_NOT_FOUND", api("$clientPath?date=$first", clientId, status = 400).value("code"))
        }

    @Test
    fun invalidRolePeriodAndDraftReturnStructuredErrors() =
        postgresTest {
            api(schedule, null, range("trainer"), status = 401)
            assertEquals("ROLE_FORBIDDEN", api(schedule, clientId, range("trainer"), status = 403).value("code"))
            api(create, clientId, draft(rel), "client", 403)
            api(create, otherCoach, draft(rel), "foreign", 400)
            assertEquals("MISSING_IDEMPOTENCY_KEY", api(create, coach, draft(rel), status = 400).value("code"))
            assertEquals("INVALID_REQUEST", api(schedule, coach, range("trainer", "bad"), status = 400).value("code"))
            api(schedule, coach, range("trainer").replace(first, "2031-01-03"), status = 400)
            for (invalid in listOf(draft(rel, "23:00"), draft(rel).replace("Бег", ""), draft(rel).replace(":60", ":30"))) {
                assertEquals("INVALID_APPOINTMENT", api(create, coach, invalid, "invalid", 422).value("code"))
            }
            assertEquals(0L, number("SELECT COUNT(*) FROM events WHERE relationship_id = $rel"))
        }

    @Test
    fun bothParticipantsAreProtectedAndBatchRollsBackOnLastConflict() =
        postgresTest {
            sql("INSERT INTO relationships (coach_id, client_id) VALUES ($coach,$otherClient),($otherCoach,$clientId)")
            val sameCoach = number("SELECT id FROM relationships WHERE coach_id = $coach AND client_id = $otherClient")
            val sameClient = number("SELECT id FROM relationships WHERE coach_id = $otherCoach AND client_id = $clientId")
            api(create, coach, draft(rel, dates = listOf(last)), "initial")
            for ((id, user) in listOf(sameCoach to coach, sameClient to otherCoach)) {
                val result = api(create, user, draft(id, "10:30", listOf(first, last)), "overlap-$id", 409)
                assertEquals("TIME_CONFLICT", result.value("code"))
                assertEquals(0L, number("SELECT COUNT(*) FROM events WHERE relationship_id = $id"))
                api(create, user, draft(id, "11:00", listOf(last)), "overlap-$id")
            }
        }

    @Test
    fun concurrentBookingsAcrossRelationshipsReserveOnlyOneSlot() =
        postgresTest {
            sql("INSERT INTO relationships (coach_id, client_id) VALUES ($coach,$otherClient),($otherCoach,$clientId)")
            val sameCoach = number("SELECT id FROM relationships WHERE coach_id = $coach AND client_id = $otherClient")
            val sameClient = number("SELECT id FROM relationships WHERE coach_id = $otherCoach AND client_id = $clientId")

            suspend fun race(
                day: String,
                competitor: Long,
                relationship: Long,
            ) = coroutineScope {
                val pair = listOf(coach to rel, competitor to relationship)
                val statuses =
                    pair
                        .map { (user, id) ->
                            async { request(create, user, draft(id, dates = listOf(day)), "$day-$id").status.value }
                        }.awaitAll()
                assertEquals(listOf(200, 409), statuses.sorted())
            }
            race(first, coach, sameCoach)
            race(last, otherCoach, sameClient)
            assertEquals(2L, number("SELECT COUNT(*) FROM events"))
        }

    @Test
    fun localDateUsesHalfOpenBoundsAndCancelledEventsDoNotReserveTime() =
        postgresTest {
            sql(
                """INSERT INTO events(relationship_id, start_time, end_time, is_cancelled) VALUES
            ($rel, '$first 00:00+03', '$first 01:00+03', FALSE),
            ($rel, '2030-12-31 00:00+03', '2030-12-31 01:00+03', FALSE),
            ($rel, '$first 10:00+03', '$first 11:00+03', TRUE)""",
            )
            val path = "GET /relationships/clients/rel-$rel/trainings?date=$first"
            assertEquals("00:00", api(path, coach).rows("trainings").single().value("start_time"))
            api(create, coach, draft(rel), "rebook")
            assertEquals(2, api(path, coach).rows("trainings").size)
        }

    @Test
    fun onlyOngoingAppointmentIsActive() =
        postgresTest {
            sql(
                """INSERT INTO events(relationship_id, start_time, end_time) VALUES
            ($rel, now() - interval '30 minutes', now() + interval '30 minutes'),
            ($rel, now() + interval '1 hour', now() + interval '2 hours')""",
            )
            val today = LocalDate.now(ZoneOffset.UTC)
            val period = range("trainer", "UTC", today.minusDays(1).toString(), today.plusDays(1).toString())
            val appointments = api(schedule, coach, period).rows("appointments")
            assertEquals(listOf("ACTIVE", "SOON"), appointments.map { it.value("status") })
        }

    @Test
    fun legacyEditChecksBothRelationshipsExcludesItselfAndPreservesTitle() =
        postgresTest {
            sql("INSERT INTO relationships (coach_id, client_id) VALUES ($otherCoach,$otherClient)")
            val foreign = number("SELECT id FROM relationships WHERE coach_id = $otherCoach AND client_id = $otherClient")

            fun body(
                relationship: Long,
                end: String = "11:00:00",
            ) = """
            {"relationship_id":$relationship,"start_time":"2030-01-01 10:00:00",
             "end_time":"2030-01-01 $end","comment":"Бег","is_cancelled":false}
        """
            val id = api("POST /event/create", coach, body(rel)).value("id").toLong()
            sql("UPDATE events SET title = 'Силовая' WHERE id = $id")
            api("PUT /event/$id", coach, body(rel))
            api("PUT /event/$id", coach, body(rel, "09:00:00"), status = 400)
            api("PUT /event/$id", coach, body(foreign), status = 400)
            api("PUT /event/$id", otherCoach, body(foreign), status = 400)
            api("POST /event/create", coach, body(rel), status = 409)
            assertEquals(1L, number("SELECT COUNT(*) FROM events WHERE id = $id AND relationship_id = $rel AND title = 'Силовая'"))
        }
}

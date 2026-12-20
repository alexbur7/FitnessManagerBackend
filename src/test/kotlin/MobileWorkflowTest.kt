package ru.alexbur.backend

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MobileWorkflowTest {
    @Test
    fun mobileRoutesRequireAuthenticationBeforeParsingPayloads() =
        fixtureTest {
            val routes =
                listOf(
                    "GET /me",
                    "PATCH /me",
                    "GET /relationships/invitations/current",
                    "POST /relationships/invitations",
                    "POST /relationships/invitations/preview",
                    "POST /relationships/trainers",
                    "GET /relationships/clients",
                    "GET /relationships/trainers",
                    "GET /relationships/clients/rel-1",
                    "GET /relationships/trainers/rel-1",
                    "GET /relationships/clients/rel-1/trainings",
                    "GET /relationships/trainers/rel-1/trainings",
                    "POST /calendar/appointments",
                    "POST /calendar/appointments/create",
                    "GET /progress",
                    "PUT /progress/weight/2024-01-02",
                )
            for (route in routes) {
                assertEquals(JsonPrimitive("UNAUTHORIZED"), api(route, null, status = 401)["code"], route)
            }
        }

    @Test
    fun invitationReplaySurvivesApplicationRestart() =
        postgresSchema { url, user, password ->
            val issue = "POST /relationships/invitations"
            lateinit var issued: JsonObject
            fixtureTest(url, user, password) {
                issued = api(issue, coach, "{}", "retry")
            }
            fixtureTest(url, user, password, seed = false) {
                assertEquals(issued, api(issue, coach, "{}", "retry"))
                assertEquals(1L, number("SELECT count(*) FROM trainer_invitations"))
            }
        }

    @Test
    fun twoAccountsShareAppointmentsBalanceAndWeight() =
        postgresTest {
            sql("UPDATE profile SET type_profile=NULL WHERE user_id IN ($otherCoach,$otherClient)")
            api("PATCH /me", otherCoach, """{"active_role":"trainer","full_name":"Орлова Марина"}""")
            api("PATCH /me", otherClient, """{"active_role":"client","full_name":"Фомин Иван"}""")
            val issued = api("POST /relationships/invitations", otherCoach, "{}", "issue")
            val code = issued.getValue("invitation").jsonObject.getValue("code")
            val body = """{"code":$code}"""
            val trainer = api("POST /relationships/invitations/preview", otherClient, body)
            assertEquals(JsonPrimitive("Орлова"), trainer["last_name"])
            val link = api("POST /relationships/trainers", otherClient, body, "connect")
            val id = link.getValue("relationships_id").jsonPrimitive.content
            val purchase = """{"relationships_id":${id.removePrefix("rel-")},"event_counts":5}"""
            api("POST /training-purchases/create", otherCoach, purchase)
            val clientPath = "GET /relationships/clients/$id"
            val trainerPath = "GET /relationships/trainers/$id"
            assertEquals(JsonPrimitive(5), api(trainerPath, otherClient)["remaining_workouts"])

            val create = "POST /calendar/appointments/create"
            val draft = """{"relationships_id":"$id","dates":["2031-02-10","2031-02-11"],
            "time_zone":"Europe/Moscow","start_time":"10:00","duration_minutes":60,"title":"Бег"}"""
            val result = api(create, otherCoach, draft, "batch")
            val reversed =
                JsonObject(
                    Json
                        .parseToJsonElement(draft)
                        .jsonObject.entries
                        .reversed()
                        .associate { it.toPair() },
                )
            assertEquals(result, api(create, otherCoach, reversed.toString(), "batch"))
            val ids = result.getValue("appointment_ids").jsonArray
            assertEquals(2, ids.size)

            suspend fun schedule(
                user: Long,
                role: String,
            ) = api(
                "POST /calendar/appointments",
                user,
                """{"role":"$role","time_zone":"Europe/Moscow","start_date":"2031-02-10","end_date":"2031-02-11"}""",
            ).getValue("appointments").jsonArray.map { it.jsonObject.getValue("id") }
            assertEquals(ids.toList(), schedule(otherCoach, "trainer"))
            assertEquals(ids.toList(), schedule(otherClient, "client"))
            assertTrue(schedule(coach, "trainer").isEmpty())
            for ((path, user) in listOf(clientPath to otherCoach, trainerPath to otherClient)) {
                val daily = api("$path/trainings?date=2031-02-11", user).getValue("trainings").jsonArray
                assertEquals(ids.last(), daily.single().jsonObject["id"])
            }
            api("PUT /progress/weight/2024-01-02", otherClient, """{"tenths":675}""")
            val progress = api("PUT /progress/weight/2024-01-02", otherClient, """{"tenths":685}""")
            assertEquals(
                JsonPrimitive(685),
                progress
                    .getValue("history")
                    .jsonArray
                    .single()
                    .jsonObject["tenths"],
            )
            val card = api(clientPath, otherCoach)
            assertEquals(JsonPrimitive(68.5), card["weight_kg"])
            assertEquals(JsonPrimitive(3), card["remaining_workouts"])
            assertEquals(card["remaining_workouts"], api(trainerPath, otherClient)["remaining_workouts"])
            val legacy =
                api("GET /relationships/coaches", otherClient)
                    .getValue("coaches")
                    .jsonArray
                    .single()
                    .jsonObject
            assertEquals(card["remaining_workouts"], legacy["remaining_count"])
            assertEquals(id, "rel-" + legacy.getValue("relationship_id").jsonPrimitive.content)
            api(clientPath, coach, status = 400)
            api(trainerPath, clientId, status = 400)
        }

    @Test
    fun expiredKeysCanBeReusedAndOldResponsesAreRemoved() =
        postgresTest {
            val issue = "POST /relationships/invitations"
            val original = api(issue, coach, "{}", "first")
            api(issue, otherCoach, "{}", "unused")
            sql("UPDATE api_idempotency SET expires_at = CURRENT_TIMESTAMP - INTERVAL '1 hour'")
            val renewed = api(issue, coach, "{}", "first")
            assertNotEquals(original, renewed)
            assertEquals(renewed, api(issue, coach, "{}", "first"))
            assertEquals(1L, number("SELECT count(*) FROM api_idempotency"))
        }
}

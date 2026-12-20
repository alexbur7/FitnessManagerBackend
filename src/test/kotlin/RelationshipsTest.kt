package ru.alexbur.backend

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import relationships.client
import relationships.trainer
import ru.alexbur.backend.di.BaseModule
import ru.alexbur.backend.relationships.service.RelationshipRow
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RelationshipsTest {
    private val current = "GET /relationships/invitations/current"
    private val issue = "POST /relationships/invitations"
    private val preview = "POST /relationships/invitations/preview"
    private val connect = "POST /relationships/trainers"
    private val clients = "GET /relationships/clients"
    private val trainers = "GET /relationships/trainers"

    private fun JsonObject.field(name: String) = getValue(name).jsonPrimitive.content

    private fun JsonObject.rows(name: String) = getValue(name).jsonArray

    private fun JsonObject.invite() = getValue("invitation").jsonObject

    private fun JsonObject.payload() = """{"code":" ${invite().field("code").lowercase()} "}"""

    @Test
    fun cardsUseDifferentFieldsFromListItems() {
        val date = LocalDate.of(2026, 3, 5)
        val row = RelationshipRow(42, "Анна", "Смирнова", date, 3, 20, 167, date.minusYears(30), 68400)
        val client = BaseModule.json.encodeToJsonElement(row.client()).jsonObject
        assertEquals(setOf("relationships_id", "first_name", "last_name", "remaining_workouts", "workouts_status"), client.keys)
        assertEquals("rel-42", client.field("relationships_id"))
        assertEquals("Новый", client.field("workouts_status"))
        assertNull(row.client(date).status)
        assertEquals(29, row.client(date.minusDays(1)).age)
        assertEquals(30, row.client(date).age)
        assertEquals(68.4, row.client(date).weightKg)
        assertNull(row.copy(remaining = 6).client().status)
        val trainer = BaseModule.json.encodeToJsonElement(row.trainer()).jsonObject
        assertEquals(setOf("relationships_id", "first_name", "last_name", "total_workouts"), trainer.keys)
        assertEquals("3", trainer.field("total_workouts"))
        assertEquals(20, row.trainer(detail = true).remaining)
    }

    @Test
    fun renewPreviewAndConnectAreRoleBoundAndIdempotent() =
        postgresTest {
            sql(
                "UPDATE profile SET first_name='Павел', second_name='Петров', " +
                    "specialty='Бег', experience_years=0 WHERE user_id=$otherCoach",
            )
            assertEquals(JsonNull, api(current, otherCoach)["invitation"])
            api(current, clientId, status = 403)
            api(issue, clientId, "{}", "bad-role", 403)
            assertEquals("MISSING_IDEMPOTENCY_KEY", api(issue, otherCoach, "{}", status = 400).field("code"))
            val old = api(issue, otherCoach, "{}", "old")
            val issued = api(issue, otherCoach, "{}", "new")
            assertNotEquals(old, issued)
            assertEquals(issued, api(current, otherCoach))
            assertEquals(old, api(issue, otherCoach, "{}", "old"))
            assertEquals(issued, api(current, otherCoach))
            assertTrue(issued.invite().field("code").matches(Regex("IP-[A-Z0-9]{4}")))
            val today = LocalDate.now(ZoneId.of("Europe/Moscow"))
            assertEquals(today.plusDays(6).toString(), issued.invite().field("expires_on"))
            val body = issued.payload()
            api(preview, coach, body, status = 403)
            assertEquals("INVITATION_INVALID", api(preview, clientId, old.payload(), status = 400).field("code"))
            assertEquals("INVITATION_INVALID", api(connect, clientId, old.payload(), "x", 400).field("code"))
            sql("UPDATE trainer_invitations SET expires_on='$today' WHERE revoked_at IS NULL")
            val trainer = api(preview, clientId, body)
            assertEquals("Павел", trainer.field("first_name"))
            assertEquals("Петров", trainer.field("last_name"))
            assertEquals("Бег", trainer.field("specialty"))
            assertEquals("0", trainer.field("experience_years"))
            assertEquals(0L, number("SELECT count(*) FROM relationships WHERE coach_id=$otherCoach"))
            val results =
                coroutineScope {
                    List(2) { async { api(connect, clientId, body, "connect") } }.map { it.await() }
                }
            assertEquals(results.first(), results.last())
            val id = results.first().field("relationships_id")
            assertEquals(1L, number("SELECT count(*) FROM relationships WHERE coach_id=$otherCoach"))
            assertEquals(
                id,
                api(clients, otherCoach)
                    .rows("clients")
                    .single()
                    .jsonObject
                    .field("relationships_id"),
            )
            assertEquals(
                id,
                api(trainers + "?query=петр", clientId)
                    .rows("trainers")
                    .single()
                    .jsonObject
                    .field("relationships_id"),
            )
            assertEquals("IDEMPOTENCY_CONFLICT", api(connect, clientId, old.payload(), "connect", 409).field("code"))
            assertEquals("ALREADY_CONNECTED", api(connect, clientId, body, "other", 409).field("code"))
            assertEquals("ALREADY_CONNECTED", api(preview, clientId, body, status = 409).field("code"))
            assertNotEquals(id, api(connect, otherClient, body, "connect").field("relationships_id"))
        }

    @Test
    fun legacyInviteIsRestrictedToItsRecipientAndRejectsDuplicate() =
        postgresTest {
            val legacy = api("POST /linking/generate-code", coach, """{"client_id":$clientId}""")
            val request = """{"code":"${legacy.field("code")}"}"""
            api("POST /linking/bind", otherClient, request, status = 400)
            api("POST /linking/bind", clientId, request, status = 409)
            assertEquals(1L, number("SELECT count(*) FROM relationships"))
            assertEquals(1L, number("SELECT count(*) FROM linking"))
        }

    @Test
    fun expiredInvitationCannotBeUsedAfterPreview() =
        postgresTest {
            val body = api(issue, coach, "{}", "issue").payload()
            api(preview, otherClient, body)
            sql("UPDATE trainer_invitations SET expires_on=DATE '2000-01-01'")
            assertEquals("INVITATION_EXPIRED", api(connect, otherClient, body, "bind", 410).field("code"))
            assertEquals("INVITATION_EXPIRED", api(preview, otherClient, body, status = 410).field("code"))
            assertEquals(0L, number("SELECT count(*) FROM relationships WHERE client_id=$otherClient"))
        }

    @Test
    fun searchPrecedesPaginationAndWildcardsAreLiteral() =
        postgresTest {
            sql("UPDATE profile SET first_name='Анна', second_name='Ёлкина' WHERE user_id=$clientId")
            sql("UPDATE profile SET first_name='Мария', second_name='Козлова' WHERE user_id=$otherClient")
            sql("INSERT INTO relationships (coach_id,client_id) VALUES ($coach,$otherClient),($otherCoach,$clientId)")
            api(clients, null, status = 401)
            api(clients, clientId, status = 403)
            api(trainers, coach, status = 403)
            api("$clients?offset=-1", coach, status = 400)
            api("$trainers?limit=test", clientId, status = 400)
            api("$clients?limit=0", coach, status = 400)
            val filtered = api("$clients?limit=1&query=кОзЛ", coach)
            assertEquals("1", filtered.field("total"))
            assertEquals(
                "Мария",
                filtered
                    .rows("clients")
                    .single()
                    .jsonObject
                    .field("first_name"),
            )
            val empty = api("$clients?offset=2&query=ёлк", coach)
            assertEquals("1", empty.field("total"))
            assertTrue(empty.rows("clients").isEmpty())
            assertEquals("0", api("$clients?query=_", coach).field("total"))
            assertEquals("0", api("$clients?query=%25", coach).field("total"))
            assertEquals("2", api("$trainers?offset=2", clientId).field("total"))
            assertEquals(1, api("$trainers?offset=1&limit=1", clientId).rows("trainers").size)
        }

    @Test
    fun cardAndListCountsMatchAndRespectOwnership() =
        postgresTest {
            val clientPath = "$clients/rel-$rel"
            val trainerPath = "$trainers/rel-$rel"
            api(clientPath, clientId, status = 403)
            api(trainerPath, coach, status = 403)
            assertEquals("RELATIONSHIP_NOT_FOUND", api(clientPath, otherCoach, status = 400).field("code"))
            assertEquals("RELATIONSHIP_NOT_FOUND", api(trainerPath, otherClient, status = 400).field("code"))
            assertEquals("CLIENT_PROFILE_INCOMPLETE", api(clientPath, coach, status = 400).field("code"))
            sql("UPDATE profile SET height_cm=172, date_birthday='1990-01-01' WHERE user_id=$clientId")
            sql(
                """INSERT INTO history_weight(client_id, date, measurement_date, weight_gm)
            VALUES ($clientId, now(), '2026-03-26', 68400), ($clientId, now(), '2026-03-25', 70900)""",
            )
            sql("INSERT INTO training_purchases(relationships_id,event_counts) VALUES ($rel,4),($rel,3)")
            sql(
                """INSERT INTO events(relationship_id, start_time, end_time, title, is_cancelled) VALUES
            ($rel, now()-interval '2 hours', now()-interval '1 hour', 'Бег', false),
            ($rel, now()+interval '1 hour', now()+interval '2 hours', 'Йога', false),
            ($rel, now()-interval '5 hours', now()-interval '4 hours', 'Бег', true)""",
            )
            val client = api(clientPath, coach)
            val trainer = api(trainerPath, clientId)
            assertEquals(client["client_since"], trainer["trainer_since"])
            assertEquals("68.4", client.field("weight_kg"))
            assertEquals("172", client.field("height_cm"))
            assertEquals((LocalDate.now(ZoneId.of("Europe/Moscow")).year - 1990).toString(), client.field("age"))
            assertEquals("5", client.field("remaining_workouts"))
            assertEquals("5", trainer.field("remaining_workouts"))
            assertEquals("1", trainer.field("total_workouts"))
            assertEquals("Пора предложить продление!", client.field("workouts_status"))
            assertEquals("Пора продлить!", trainer.field("workouts_status"))
            assertEquals(
                "1",
                api(trainers, clientId)
                    .rows("trainers")
                    .single()
                    .jsonObject
                    .field("total_workouts"),
            )
            val item = api(clients, coach).rows("clients").single().jsonObject
            assertEquals("Мало", item.field("workouts_status"))
            assertEquals("5", item.field("remaining_workouts"))
            assertFalse("weight_kg" in item)
            sql("UPDATE relationships SET is_deleted=TRUE WHERE id=$rel")
            api(clientPath, coach, status = 400)
            api(trainerPath, clientId, status = 400)
            assertEquals("0", api(clients, coach).field("total"))
            assertEquals("0", api(trainers, clientId).field("total"))
        }
}

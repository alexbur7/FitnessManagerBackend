package ru.alexbur.backend

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AccountTest {
    @Test
    fun firstUseAndPartialUpdates() =
        fixtureTest {
            sql("DELETE FROM profile WHERE user_id=$otherClient")
            val initial = api("GET /me", otherClient)
            assertEquals(JsonNull, initial.getValue("active_role"))
            assertEquals(JsonNull, initial.getValue("birth_date"))
            assertEquals(JsonPrimitive("person-$otherClient"), initial["id"])
            assertEquals(JsonPrimitive("other-client@example.com"), initial["email"])
            assertEquals(JsonPrimitive("Europe/Moscow"), initial["time_zone"])
            assertEquals(JsonPrimitive(true), initial["notifications_enabled"])
            assertEquals(listOf("trainer", "client"), initial.getValue("roles").jsonArray.map { it.jsonPrimitive.content })
            val update = api("PATCH /me", otherClient, """{"active_role":"client","notifications_enabled":false}""")
            assertEquals(JsonPrimitive("client"), update["active_role"])
            val personal = api("PATCH /me", otherClient, """{"full_name":"  Орлова  Анна Игоревна ","birth_date":"2000-02-29"}""")
            assertEquals(JsonPrimitive("Орлова Анна Игоревна"), personal["full_name"])
            assertEquals(JsonPrimitive("2000-02-29"), personal["birth_date"])
            assertEquals(JsonPrimitive(false), personal["notifications_enabled"])
            assertEquals(personal, api("GET /me", otherClient))
            assertEquals(HttpStatusCode.OK, request("PUT /profile/type", otherClient, """{"is_trainer":true}""").status)
            val trainer = api("GET /me", otherClient)
            assertEquals(JsonPrimitive("trainer"), trainer["active_role"])
            assertEquals(personal["id"], trainer["id"])
            assertEquals(personal["full_name"], trainer["full_name"])
        }

    @Test
    fun invalidUpdatesAreAtomicAndCannotChangeAnotherUser() =
        fixtureTest {
            assertEquals(JsonPrimitive("UNAUTHORIZED"), api("GET /me", null, status = 401)["code"])
            assertTrue(request("GET /me", null).headers[HttpHeaders.WWWAuthenticate]?.startsWith("Bearer") == true)
            api("PATCH /me", clientId, status = 415)
            val initial = api("GET /me", clientId)
            for (invalid in listOf(
                "{}",
                "{",
                "[]",
                """{"email":"other@example.com"}""",
                """{"full_name":null}""",
                """{"user_id":$coach,"active_role":"trainer"}""",
            )) {
                api("PATCH /me", clientId, invalid, status = 400)
            }
            api("PATCH /me", clientId, """{"active_role":"admin"}""", status = 403)
            api("PATCH /me", clientId, """{"full_name":"Анна"}""", status = 422)
            api("PATCH /me", clientId, """{"notifications_enabled":"false"}""", status = 422)
            val error = api("PATCH /me", clientId, """{"active_role":"trainer","birth_date":"2025-02-29"}""", status = 422)
            assertEquals(JsonPrimitive("INVALID_BIRTH_DATE"), error["code"])
            assertEquals(initial, api("GET /me", clientId))
            api("GET /me", 999L, status = 401)
        }

    @Test
    fun concurrentFirstUpdatesKeepBothChanges() =
        postgresTest {
            sql("DELETE FROM profile WHERE user_id = $otherClient")
            coroutineScope {
                val a = async { api("PATCH /me", otherClient, """{"active_role":"trainer"}""") }
                val b = async { api("PATCH /me", otherClient, """{"full_name":"Иванова Анна"}""") }
                a.await()
                b.await()
            }
            val me = api("GET /me", otherClient)
            assertEquals(JsonPrimitive("trainer"), me["active_role"])
            assertEquals(JsonPrimitive("Иванова Анна"), me["full_name"])
            assertEquals(1, number("SELECT COUNT(*) FROM profile WHERE user_id=$otherClient"))
        }
}

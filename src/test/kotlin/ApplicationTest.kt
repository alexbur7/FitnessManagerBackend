package ru.alexbur.backend

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import ru.alexbur.backend.auth.service.EmailOtpDelivery
import ru.alexbur.backend.auth.service.OtpSender
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApplicationTest {
    @Test
    fun configuredModuleNameResolvesToTheOnlyEntryPoint() =
        testApplication {
            val moduleClass = Class.forName("ru.alexbur.backend.ApplicationKt")
            val module = moduleClass.declaredMethods.single { it.name == "module" }
            assertEquals(listOf(Application::class.java), module.parameterTypes.toList())

            environment {
                config =
                    fixtureApplicationConfig().apply {
                        put("ktor.application.modules", listOf("ru.alexbur.backend.ApplicationKt.module"))
                    }
            }
            assertEquals(HttpStatusCode.Unauthorized, client.get("/relationships/clients").status)
        }

    @Test
    fun rejectsMalformedOtpRequestsAndUnauthenticatedAccess() =
        fixtureTest(seed = false) {
            for (body in listOf(
                "{",
                "[]",
                "{}",
                """{"email":null}""",
                """{"email":"broken"}""",
                """{"email":"fixture@example.com\r\nBcc: another@example.com"}""",
            )) {
                val error = api(ISSUE, null, body, status = 400)
                assertEquals("ValidationError", error.code())
            }
            for (body in listOf(
                "{}",
                """{"challenge_id":"1-1-1-1-1","otp":"000123"}""",
                """{"challenge_id":"00000000-0000-4000-8000-000000000000","otp":123456}""",
                confirmBody("00000000-0000-4000-8000-000000000000", "12x456"),
            )) {
                val error = api(CONFIRM, null, body, status = 400)
                assertEquals("ValidationError", error.code())
            }

            assertEquals(401, request("GET /relationships/clients", null).status.value)
        }

    @Test
    fun emailOtpCreatesUserAndSessionOnlyOnceAndRefreshStillWorks() =
        otpTest { mail ->
            val challenge = issue("  Member@Example.COM  ")
            assertEquals(setOf("challenge_id", "expires_in", "resend_after"), challenge.keys)
            val id = challenge.id()
            assertEquals(4, UUID.fromString(id).version())
            assertEquals(JsonPrimitive(300), challenge["expires_in"])
            assertEquals(JsonPrimitive(60), challenge["resend_after"])
            val (email, otp) = mail.remove()
            assertEquals("member@example.com", email)
            assertTrue(Regex("[0-9]{6}").matches(otp))
            assertEquals(0L, number("SELECT count(*) FROM users"))
            assertEquals(32L, number("SELECT octet_length(code_mac) FROM email_otp"))

            val results =
                coroutineScope {
                    List(2) { async { request(CONFIRM, null, confirmBody(id, otp)) } }.map { it.await() }
                }
            assertEquals(listOf(200, 400), results.map { it.status.value }.sorted())
            val tokens = results.first { it.status.value == 200 }.json()["data"]!!.jsonObject
            assertEquals(
                "OTP_EXPIRED",
                results
                    .first { it.status.value == 400 }
                    .json()["error"]!!
                    .jsonObject
                    .code(),
            )
            assertEquals(1L, number("SELECT count(*) FROM users WHERE email = 'member@example.com'"))
            assertEquals(1L, number("SELECT count(*) FROM sessions"))
            assertNull(value("SELECT code_mac FROM email_otp"))

            val refreshToken = tokens["refresh_token"]!!.jsonPrimitive.content
            assertTrue(tokens["access_token"]!!.jsonPrimitive.content.isNotBlank())
            assertEquals(200, refresh(refreshToken).status.value)

            val account = api("GET /me", 1)
            assertEquals(JsonPrimitive(email), account["email"])
            assertFalse("phone" in account)
            assertEquals(JsonNull, account["active_role"])
            assertEquals(JsonNull, account["birth_date"])

            sql("UPDATE email_otp SET last_request_at = clock_timestamp() - interval '61 seconds'")
            val nextChallenge = issue("member@example.com").id()
            api(CONFIRM, null, confirmBody(nextChallenge, mail.remove().second))
            assertEquals(1L, number("SELECT count(*) FROM users"))
        }

    @Test
    fun onlyOneConcurrentIssueSendsMailAndResendInvalidatesEarlierChallenge() =
        otpTest { mail ->
            val results =
                coroutineScope {
                    List(2) { async { request(ISSUE, null, """{"email":"fixture@example.com"}""") } }.map { it.await() }
                }
            assertEquals(listOf(200, 429), results.map { it.status.value }.sorted())
            val oldChallenge =
                results
                    .first { it.status.value == 200 }
                    .json()["data"]!!
                    .jsonObject
                    .id()
            assertEquals(
                "OTP_RATE_LIMIT",
                results
                    .first { it.status.value == 429 }
                    .json()["error"]!!
                    .jsonObject
                    .code(),
            )
            assertEquals(1, mail.size)
            val oldOtp = mail.remove().second
            sql("UPDATE email_otp SET last_request_at = clock_timestamp() - interval '61 seconds'")
            val currentChallenge = issue(" FIXTURE@example.com ").id()
            assertNotEquals(oldChallenge, currentChallenge)
            assertEquals("OTP_EXPIRED", api(CONFIRM, null, confirmBody(oldChallenge, oldOtp), status = 400).code())
            api(CONFIRM, null, confirmBody(currentChallenge, mail.remove().second))
        }

    @Test
    fun rejectsWrongExpiredAndUnknownChallengesAndEnforcesLimits() =
        otpTest { mail ->
            val id = issue("fixture@example.com").id()
            val otp = mail.remove().second
            val wrong = if (otp == "000000") "000001" else "000000"
            repeat(4) {
                assertEquals("INVALID_OTP", api(CONFIRM, null, confirmBody(id, wrong), status = 400).code())
            }
            assertEquals("OTP_RATE_LIMIT", api(CONFIRM, null, confirmBody(id, wrong), status = 429).code())
            assertEquals("OTP_RATE_LIMIT", api(CONFIRM, null, confirmBody(id, otp), status = 429).code())
            assertEquals(5L, number("SELECT attempts FROM email_otp"))

            sql("UPDATE email_otp SET expires_at = clock_timestamp() - interval '1 second'")
            assertEquals("OTP_EXPIRED", api(CONFIRM, null, confirmBody(id, otp), status = 400).code())
            val unknown = UUID.randomUUID().toString()
            assertEquals("OTP_EXPIRED", api(CONFIRM, null, confirmBody(unknown, otp), status = 400).code())
            assertEquals(0L, number("SELECT count(*) FROM users"))

            repeat(4) {
                sql("UPDATE email_otp SET last_request_at = clock_timestamp() - interval '61 seconds'")
                issue("fixture@example.com")
            }
            sql("UPDATE email_otp SET last_request_at = clock_timestamp() - interval '61 seconds'")
            assertEquals("OTP_RATE_LIMIT", api(ISSUE, null, """{"email":"fixture@example.com"}""", status = 429).code())
            assertEquals(4, mail.size)

            sql(
                """
            UPDATE email_otp SET request_times = ARRAY(
                SELECT requested_at - interval '61 minutes'
                FROM unnest(request_times) WITH ORDINALITY AS history(requested_at, position)
                ORDER BY position
            )
        """,
            )
            issue("fixture@example.com")
            assertEquals(5L, number("SELECT cardinality(request_times) FROM email_otp"))
        }

    @Test
    fun resendLimitUsesRollingHourEvenAfterFirstRequestExpires() =
        otpTest { mail ->
            issue("fixture@example.com")
            // Model minute 60 with a one-second margin at the boundaries. The sends
            // at minutes 56 through 59 remain within the last hour.
            sql(
                """
            UPDATE email_otp SET
                last_request_at = statement_timestamp() - interval '61 seconds',
                request_times = ARRAY(
                    SELECT statement_timestamp() - make_interval(secs => age)
                    FROM unnest(ARRAY[3601, 241, 181, 121, 61]) WITH ORDINALITY AS history(age, position)
                    ORDER BY position
                )
        """,
            )
            val currentChallenge = issue("fixture@example.com").id()

            // At minute 61 the cooldown has elapsed, but there are still five recent sends.
            sql(
                """
            UPDATE email_otp SET
                last_request_at = last_request_at - interval '61 seconds',
                request_times = ARRAY(
                    SELECT requested_at - interval '61 seconds'
                    FROM unnest(request_times) WITH ORDINALITY AS history(requested_at, position)
                    ORDER BY position
                )
        """,
            )
            val error = api(ISSUE, null, """{"email":"fixture@example.com"}""", status = 429)
            assertEquals("OTP_RATE_LIMIT", error.code())
            assertEquals(2, mail.size)
            assertEquals(currentChallenge, value("SELECT challenge_id FROM email_otp"))
        }

    @Test
    fun failedDeliveryDoesNotActivateChallengeOrCreateUser() =
        otpTest(delivered = false) { mail ->
            val error = api(ISSUE, null, """{"email":"fixture@example.com"}""", status = 503)
            assertEquals("OTP_DELIVERY_FAILED", error.code())
            val id = value("SELECT challenge_id FROM email_otp")!!
            val otp = mail.remove().second
            assertNull(value("SELECT code_mac FROM email_otp"))
            assertEquals("OTP_EXPIRED", api(CONFIRM, null, confirmBody(id, otp), status = 400).code())
            assertEquals(0L, number("SELECT count(*) FROM users"))
            assertEquals(0L, number("SELECT count(*) FROM sessions"))
        }

    @Test
    fun normalizedVariantsShareCooldownWhileAnotherAddressCanSignIn() =
        otpTest { mail ->
            val firstChallenge = issue(" First@Example.COM ").id()
            val retry = api(ISSUE, null, """{"email":"first@example.com"}""", status = 429)
            assertEquals("OTP_RATE_LIMIT", retry.code())

            val secondChallenge = issue(" Second@Example.COM ").id()
            assertNotEquals(firstChallenge, secondChallenge)
            val (firstAddress, firstCode) = mail.remove()
            val (secondAddress, secondCode) = mail.remove()
            assertEquals("first@example.com", firstAddress)
            assertEquals("second@example.com", secondAddress)
            assertTrue(mail.isEmpty())

            api(CONFIRM, null, confirmBody(secondChallenge, secondCode))
            assertEquals(secondAddress, value("SELECT email FROM users"))
            api(CONFIRM, null, confirmBody(firstChallenge, firstCode))
            assertEquals(2L, number("SELECT count(*) FROM users"))
            assertEquals(2L, number("SELECT count(DISTINCT user_id) FROM sessions"))
        }

    @Test
    fun leadingZeroCodeOnlyVerifiesItsOwnChallenge() =
        postgresSchema { url, user, password ->
            val delivery = EmailOtpDelivery(ByteArray(32), OtpSender { _, _ -> error("Unexpected delivery") })
            fixtureTest(url, user, password, seed = false, delivery = delivery) {
                val firstId = seedEmailChallenge(delivery, "first@example.com", "012345")
                val secondId = seedEmailChallenge(delivery, "second@example.com", "012346")
                assertEquals("ValidationError", api(CONFIRM, null, confirmBody(firstId, "12345"), status = 400).code())
                assertEquals("INVALID_OTP", api(CONFIRM, null, confirmBody(secondId, "012345"), status = 400).code())
                assertEquals(0L, number("SELECT attempts FROM email_otp WHERE email = 'first@example.com'"))
                assertEquals(1L, number("SELECT attempts FROM email_otp WHERE email = 'second@example.com'"))
                assertEquals(0L, number("SELECT count(*) FROM users"))
                assertEquals(0L, number("SELECT count(*) FROM sessions"))

                api(CONFIRM, null, confirmBody(firstId, "012345"))
                assertEquals("first@example.com", value("SELECT email FROM users"))
                api(CONFIRM, null, confirmBody(secondId, "012346"))
                assertEquals(2L, number("SELECT count(*) FROM users"))
            }
        }

    @Test
    fun rejectsLegacyPhonePayloadsAndDoesNotReserveWhenDeliveryIsUnconfigured() =
        fixtureTest(seed = false) {
            val requestError = api(ISSUE, null, """{"phone_number":"70000000001"}""", status = 400)
            val confirmError = api(CONFIRM, null, """{"user_id":1,"otp":"012345"}""", status = 400)
            assertEquals("ValidationError", requestError.code())
            assertEquals("ValidationError", confirmError.code())

            val error = api(ISSUE, null, """{"email":"fixture@example.com"}""", status = 503)
            assertEquals("OTP_DELIVERY_FAILED", error.code())
            assertEquals(0L, number("SELECT count(*) FROM email_otp"))
            assertEquals(0L, number("SELECT count(*) FROM users"))
            assertEquals(0L, number("SELECT count(*) FROM sessions"))
        }

    @Test
    fun issuedRefreshTokenRemainsBoundToTheOriginalUserAgent() =
        otpTest { mail ->
            val challengeId = issue("fixture@example.com").id()
            val login = request(CONFIRM, null, confirmBody(challengeId, mail.remove().second), userAgent = "FitnessQA/1")
            assertEquals(200, login.status.value)
            val refreshToken =
                login
                    .json()
                    .getValue("data")
                    .jsonObject
                    .getValue("refresh_token")
                    .jsonPrimitive.content

            val foreignRefresh = refresh(refreshToken, userAgent = "FitnessQA/2")
            assertEquals(401, foreignRefresh.status.value)
            assertEquals(
                "SessionNotFound",
                foreignRefresh
                    .json()
                    .getValue("error")
                    .jsonObject
                    .code(),
            )

            val originalRefresh = refresh(refreshToken, userAgent = "FitnessQA/1")
            assertEquals(200, originalRefresh.status.value)
            val data = originalRefresh.json().getValue("data").jsonObject
            assertTrue(
                data
                    .getValue("access_token")
                    .jsonPrimitive.content
                    .isNotBlank(),
            )
            assertFalse("refresh_token" in data)
            assertEquals(1L, number("SELECT count(*) FROM sessions"))
            assertEquals("FitnessQA/1", value("SELECT user_agent FROM sessions"))
        }
}

private const val ISSUE = "POST /login/get-otp"
private const val CONFIRM = "POST /login/send-otp"

private fun otpTest(
    delivered: Boolean = true,
    block: suspend MobileFixture.(ConcurrentLinkedQueue<Pair<String, String>>) -> Unit,
) = postgresSchema { url, user, password ->
    val mail = ConcurrentLinkedQueue<Pair<String, String>>()
    val delivery =
        EmailOtpDelivery(
            ByteArray(32),
            OtpSender { email, otp ->
                mail.add(email to otp)
                delivered
            },
        )
    fixtureTest(url, user, password, seed = false, delivery = delivery) { block(mail) }
}

private suspend fun MobileFixture.issue(email: String) = api(ISSUE, null, buildJsonObject { put("email", email) }.toString())

private fun confirmBody(
    challengeId: String,
    otp: String,
) = """{"challenge_id":"$challengeId","otp":"$otp"}"""

private fun JsonObject.id() = getValue("challenge_id").jsonPrimitive.content

private fun JsonObject.code() = getValue("code").jsonPrimitive.content

private suspend fun io.ktor.client.statement.HttpResponse.json() = Json.parseToJsonElement(bodyAsText()).jsonObject

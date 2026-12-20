package ru.alexbur.backend

import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import ru.alexbur.backend.auth.jwt.JwtHelper
import ru.alexbur.backend.auth.jwt.generateAccessToken
import ru.alexbur.backend.auth.service.EmailOtpDelivery
import ru.alexbur.backend.auth.service.activateEmailOtp
import ru.alexbur.backend.auth.service.reserveEmailOtp
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Each PostgreSQL test owns a fresh schema. Never read credentials from the server configuration.
internal fun postgresTest(block: suspend MobileFixture.() -> Unit) {
    postgresSchema { url, user, password -> fixtureTest(url, user, password, block = block) }
}

internal fun postgresSchema(block: (url: String, user: String, password: String) -> Unit) {
    val url = System.getenv("FM_TEST_JDBC") ?: ""
    assumeTrue("Set FM_TEST_JDBC to run PostgreSQL integration tests", url.isNotBlank())
    require(url.startsWith("jdbc:postgresql:") && '?' !in url)
    val user = System.getenv("FM_TEST_USER") ?: "fmtest"
    val password = System.getenv("FM_TEST_PASSWORD") ?: ""
    val schema = "fm_test_" + UUID.randomUUID().toString().replace("-", "")
    DriverManager.getConnection(url, user, password).use { admin ->
        admin.createStatement().use { stmt ->
            stmt.execute("CREATE SCHEMA $schema")
            try {
                block("$url?currentSchema=$schema", user, password)
            } finally {
                stmt.execute("DROP SCHEMA $schema CASCADE")
            }
        }
    }
}

internal fun fixtureApplicationConfig(
    url: String = "jdbc:h2:mem:${UUID.randomUUID()};MODE=PostgreSQL",
    user: String = "sa",
    password: String = "",
) = MapApplicationConfig(
    "postgres.url" to url,
    "postgres.user" to user,
    "postgres.password" to password,
    "jwt.secret" to UUID.randomUUID().toString(),
    "jwt.issuer" to "test-issuer",
    "jwt.audience" to "test-audience",
    "jwt.realm" to "test-realm",
)

internal fun fixtureTest(
    url: String = "jdbc:h2:mem:${UUID.randomUUID()};MODE=PostgreSQL",
    user: String = "sa",
    password: String = "",
    seed: Boolean = true,
    delivery: EmailOtpDelivery? = null,
    block: suspend MobileFixture.() -> Unit,
) = testApplication {
    lateinit var jwt: JwtHelper
    environment { config = fixtureApplicationConfig(url, user, password) }
    application {
        configureApplication(delivery)
        jwt = JwtHelper(this)
    }
    startApplication()
    DriverManager.getConnection(url, user, password).use { db ->
        val fixture = MobileFixture(client, db, jwt)
        if (seed) fixture.seed()
        fixture.block()
    }
}

internal class MobileFixture(
    private val http: HttpClient,
    private val db: Connection,
    private val jwt: JwtHelper,
) {
    val coach = 1L
    val clientId = 2L
    val otherCoach = 3L
    val otherClient = 4L
    val rel = 1L

    fun seed() {
        sql(
            """INSERT INTO users(email) VALUES ('coach@example.com'),('client@example.com'),('other-coach@example.com'),('other-client@example.com')""",
        )
        sql(
            """INSERT INTO profile(user_id, type_profile, first_name, second_name, date_birthday,
            specialty, experience_years, height_cm)
            SELECT id, MOD(id,2), 'Иван', 'Иванов', DATE '1990-01-01', 'Бег', 5, 172 FROM users""",
        )
        sql("INSERT INTO relationships(coach_id,client_id) VALUES ($coach,$clientId)")
    }

    fun sql(statement: String) {
        db.createStatement().use { it.execute(statement) }
    }

    fun number(query: String): Long = value(query)!!.toLong()

    fun value(query: String): String? =
        db.createStatement().use { stmt ->
            stmt.executeQuery(query).use { rows ->
                check(rows.next())
                rows.getString(1)
            }
        }

    fun seedEmailChallenge(
        delivery: EmailOtpDelivery,
        email: String,
        code: String,
    ): String {
        val id = UUID.randomUUID()
        check(db.reserveEmailOtp(email, id))
        check(db.activateEmailOtp(id, delivery.codeMac(id, code)))
        return id.toString()
    }

    suspend fun refresh(
        token: String,
        userAgent: String? = null,
    ): HttpResponse =
        http.post("/login/refresh") {
            bearerAuth(token)
            if (userAgent != null) header(HttpHeaders.UserAgent, userAgent)
        }

    suspend fun request(
        methodPath: String,
        user: Long?,
        body: String? = null,
        key: String? = null,
        userAgent: String? = null,
    ): HttpResponse =
        http.request(methodPath.substringAfter(' ')) {
            method = HttpMethod.parse(methodPath.substringBefore(' '))
            if (user != null) bearerAuth(jwt.generateAccessToken(user))
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            if (key != null) header("Idempotency-Key", key)
            if (userAgent != null) header(HttpHeaders.UserAgent, userAgent)
        }

    suspend fun api(
        methodPath: String,
        user: Long?,
        body: String? = null,
        key: String? = null,
        status: Int = 200,
    ): JsonObject {
        val response = request(methodPath, user, body, key)
        assertEquals(status, response.status.value, methodPath)
        val raw = response.bodyAsText()
        val result = Json.parseToJsonElement(raw).jsonObject
        val success = status in 200..299
        val value = result.getValue(if (success) "data" else "error").jsonObject
        if (!success) {
            assertTrue(
                value
                    .getValue("code")
                    .jsonPrimitive.content
                    .isNotBlank(),
            )
            assertTrue(
                value
                    .getValue("message")
                    .jsonPrimitive.content
                    .isNotBlank(),
            )
        }
        return value
    }
}

package ru.alexbur.backend

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.config.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals

class ApplicationTest {

    @Test
    fun rejectsInvalidPhoneAndUnauthenticatedAccess() = testApplication {
        environment {
            config = MapApplicationConfig(
                "postgres.url" to "jdbc:h2:mem:manager;MODE=PostgreSQL",
                "postgres.user" to "sa",
                "postgres.password" to "",
                "jwt.secret" to "test-only-signing-key",
                "jwt.issuer" to "test-issuer",
                "jwt.audience" to "test-audience",
                "jwt.realm" to "test-realm",
            )
        }
        application {
            module()
        }

        val response = client.post("/login/get-otp") {
            contentType(ContentType.Application.Json)
            setBody("""{"phone_number":"123"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        val error = Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("error").jsonObject
        assertEquals("ValidationError", error.getValue("code").jsonPrimitive.content)

        assertEquals(HttpStatusCode.Unauthorized, client.get("/relationships/clients").status)
    }

}

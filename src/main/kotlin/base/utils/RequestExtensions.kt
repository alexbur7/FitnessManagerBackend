package ru.alexbur.backend.base.utils

import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authentication
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingCall
import ru.alexbur.backend.auth.jwt.JwtHelper.Companion.USER_ID_KEY
import ru.alexbur.backend.base.errors.FitnessManagerErrors
import ru.alexbur.backend.base.errors.createBadRequestError

fun RoutingCall.getUserAgent(): String = request.headers["user-agent"] ?: "DefaultAgent"

suspend fun RoutingCall.getUserId(): Long? {
    val principal = authentication.principal<JWTPrincipal>()
    val userId = principal?.payload?.getClaim(USER_ID_KEY)?.asLong()
    if (userId == null) {
        respond(HttpStatusCode.Unauthorized, createBadRequestError(FitnessManagerErrors.UNKNOWN_USER))
    }
    return userId
}

package ru.alexbur.backend.mobile

import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.contentType
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingCall
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import ru.alexbur.backend.base.response.SuccessResponse
import ru.alexbur.backend.base.sql.transaction
import ru.alexbur.backend.base.utils.getUserId
import ru.alexbur.backend.di.BaseModule
import ru.alexbur.backend.profile.data.ProfileType
import java.sql.Connection
import java.time.ZoneId

internal data class MobileUser(
    val id: Long,
    val role: ProfileType,
    val zone: ZoneId,
)

internal class ApiFailure(
    val status: Int,
    val code: String,
    override val message: String,
) : RuntimeException(message)

internal fun fail(
    status: Int,
    code: String,
    message: String,
): Nothing = throw ApiFailure(status, code, message)

internal fun invalid(message: String = "Проверьте параметры запроса."): Nothing = fail(400, "INVALID_REQUEST", message)

internal fun forbidden(): Nothing = fail(403, "ROLE_FORBIDDEN", "Эта операция недоступна в выбранной роли.")

internal fun relationshipMissing(role: ProfileType): Nothing =
    fail(
        400,
        "RELATIONSHIP_NOT_FOUND",
        if (role == ProfileType.COACH) {
            "Клиент недоступен. Обновите список клиентов и выберите клиента заново."
        } else {
            "Тренер недоступен. Обновите список тренеров и выберите тренера заново."
        },
    )

internal fun publicRelationshipId(id: Long) = "rel-$id"

internal fun relationshipId(value: String?): Long =
    value
        ?.takeIf { it.startsWith("rel-") }
        ?.substring(4)
        ?.toLongOrNull()
        ?.takeIf { it > 0 && publicRelationshipId(it) == value }
        ?: invalid("Проверьте идентификатор связи.")

internal fun JsonObject.string(key: String) =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid("Укажите строку в поле $key.")

internal fun JsonObject.integer(key: String) =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: invalid("Укажите целое число в поле $key.")

internal const val DEFAULT_ZONE = "Europe/Moscow"

internal fun Connection.currentUser(id: Long): MobileUser {
    val sql = """SELECT p.type_profile, p.time_zone FROM users u
        LEFT JOIN profile p ON u.id = p.user_id WHERE u.id = ?"""
    prepareStatement(sql).use { stmt ->
        stmt.setLong(1, id)
        stmt.executeQuery().use { rows ->
            if (!rows.next()) fail(401, "UnknownUser", "Войдите в приложение заново.")
            val role = ProfileType.fromInt(rows.getObject("type_profile") as? Int ?: -1)
            return MobileUser(id, role, ZoneId.of(rows.getString("time_zone") ?: DEFAULT_ZONE))
        }
    }
}

internal suspend fun RoutingCall.mobile(
    role: ProfileType?,
    idempotent: Boolean = false,
    action: (Connection, MobileUser, JsonObject) -> JsonElement,
) {
    val id = getUserId() ?: return
    val body =
        if (request.httpMethod == HttpMethod.Get) {
            JsonObject(emptyMap())
        } else {
            if (!request.contentType().match(ContentType.Application.Json)) {
                fail(415, "INVALID_CONTENT_TYPE", "Ожидается JSON.")
            }
            try {
                receive<JsonObject>()
            } catch (_: BadRequestException) {
                invalid("Проверьте формат JSON. Ожидается объект.")
            }
        }
    val key = request.headers["Idempotency-Key"]
    val operation = request.httpMethod.value + " " + request.path().trimEnd('/')
    val data =
        withContext(BaseModule.dispatcherProvider.io()) {
            application.transaction { db ->
                val me = db.currentUser(id)
                if (role != null && me.role != role) forbidden()
                if (idempotent) {
                    db.once(me, operation, key, body) { action(db, me, body) }
                } else {
                    action(db, me, body)
                }
            }
        }
    respond(HttpStatusCode.OK, SuccessResponse(data))
}

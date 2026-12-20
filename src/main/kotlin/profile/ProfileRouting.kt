package ru.alexbur.backend.profile

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import ru.alexbur.backend.base.sql.transaction
import ru.alexbur.backend.base.utils.getUserId
import ru.alexbur.backend.di.BaseModule
import ru.alexbur.backend.mobile.currentUser
import ru.alexbur.backend.mobile.fail
import ru.alexbur.backend.mobile.invalid
import ru.alexbur.backend.mobile.mobile
import ru.alexbur.backend.profile.models.request.AccountPatch
import ru.alexbur.backend.profile.models.request.ProfileTypeUpdateRequest
import ru.alexbur.backend.profile.service.account
import ru.alexbur.backend.profile.service.patchAccount

internal fun Application.configureProfileRouting() {
    routing {
        authenticate("auth-jwt") {
            get("/me") {
                call.mobile(null) { db, me, _ -> Json.encodeToJsonElement(db.account(me.id)) }
            }
            patch("/me") {
                call.mobile(null) { db, me, body ->
                    if (body.values.any { it == JsonNull }) invalid("Поля профиля не могут быть null.")
                    body["notifications_enabled"]?.let {
                        if (it !is JsonPrimitive || it.isString || it.booleanOrNull == null) {
                            fail(422, "INVALID_PREFERENCE", "Укажите true или false для настройки уведомлений.")
                        }
                    }
                    val patch =
                        try {
                            Json.decodeFromJsonElement<AccountPatch>(body)
                        } catch (_: SerializationException) {
                            invalid("Проверьте названия и типы полей профиля.")
                        }
                    db.patchAccount(me, patch)
                    Json.encodeToJsonElement(db.account(me.id))
                }
            }
            put("/profile/type") {
                val id = call.getUserId() ?: return@put
                val role = if (call.receive<ProfileTypeUpdateRequest>().isTrainer) "trainer" else "client"
                withContext(BaseModule.dispatcherProvider.io()) {
                    application.transaction { db -> db.patchAccount(db.currentUser(id), AccountPatch(role = role)) }
                }
                call.respond(HttpStatusCode.OK)
            }
        }
    }
}

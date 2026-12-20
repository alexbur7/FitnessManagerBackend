package ru.alexbur.backend.history_weight

import io.ktor.server.application.Application
import io.ktor.server.auth.authenticate
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import ru.alexbur.backend.history_weight.service.readProgress
import ru.alexbur.backend.history_weight.service.recordWeight
import ru.alexbur.backend.mobile.fail
import ru.alexbur.backend.mobile.integer
import ru.alexbur.backend.mobile.invalid
import ru.alexbur.backend.mobile.mobile
import ru.alexbur.backend.mobile.parseDay
import ru.alexbur.backend.profile.data.ProfileType
import java.time.LocalDate

internal fun Application.configureProgressRouting() {
    routing {
        authenticate("auth-jwt") {
            get("/progress") {
                call.mobile(ProfileType.CLIENT) { db, me, _ ->
                    // The mobile DTO requires an explicit goal_tenths even when it is null.
                    Json.encodeToJsonElement(db.readProgress(me.id))
                }
            }
            put("/progress/weight/{date}") {
                val day = call.parameters["date"].orEmpty()
                call.mobile(ProfileType.CLIENT) { db, me, body ->
                    val date = parseDay(day) ?: invalid("Укажите дату измерения в формате ГГГГ-ММ-ДД.")
                    val tenths = body.integer("tenths")
                    if (tenths !in 1..9999) {
                        fail(422, "INVALID_MEASUREMENT", "Укажите вес от 0,1 до 999,9 кг.")
                    }
                    if (date > LocalDate.now(me.zone)) {
                        fail(422, "INVALID_MEASUREMENT", "Дата измерения не может быть в будущем.")
                    }
                    db.recordWeight(me.id, date, tenths)
                    Json.encodeToJsonElement(db.readProgress(me.id))
                }
            }
        }
    }
}

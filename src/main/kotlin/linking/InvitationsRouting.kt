package ru.alexbur.backend.linking

import io.ktor.server.application.Application
import io.ktor.server.auth.authenticate
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import ru.alexbur.backend.linking.service.Invitation
import ru.alexbur.backend.linking.service.connectTrainer
import ru.alexbur.backend.linking.service.currentInvitation
import ru.alexbur.backend.linking.service.issueInvitation
import ru.alexbur.backend.linking.service.validateInvitation
import ru.alexbur.backend.mobile.fail
import ru.alexbur.backend.mobile.invalid
import ru.alexbur.backend.mobile.mobile
import ru.alexbur.backend.mobile.publicRelationshipId
import ru.alexbur.backend.mobile.string
import ru.alexbur.backend.profile.data.ProfileType
import java.time.Instant

internal fun Application.configureInvitationsRouting() {
    val attempts = InvitationAttempts()
    routing {
        authenticate("auth-jwt") {
            get("/relationships/invitations/current") {
                call.mobile(ProfileType.COACH) { db, me, _ ->
                    db.currentInvitation(me.id).response()
                }
            }

            post("/relationships/invitations") {
                call.mobile(ProfileType.COACH, idempotent = true) { db, me, body ->
                    if (body.isNotEmpty()) invalid("Для создания приглашения отправьте пустой объект.")
                    db.issueInvitation(me.id, me.zone).response()
                }
            }

            post("/relationships/invitations/preview") {
                call.mobile(ProfileType.CLIENT) { db, me, body ->
                    attempts.record(me.id)
                    val trainer = db.validateInvitation(me.id, body.string("code"))
                    if (trainer.firstName.isNullOrBlank() || trainer.lastName.isNullOrBlank() ||
                        trainer.specialty.isNullOrBlank() || trainer.experienceYears == null
                    ) {
                        fail(
                            400,
                            "TRAINER_PROFILE_INCOMPLETE",
                            "Для приглашения тренеру нужно указать имя, фамилию, специализацию и стаж.",
                        )
                    }
                    buildJsonObject {
                        put("first_name", trainer.firstName)
                        put("last_name", trainer.lastName)
                        put("specialty", trainer.specialty)
                        put("experience_years", trainer.experienceYears)
                    }
                }
            }

            post("/relationships/trainers") {
                call.mobile(ProfileType.CLIENT, idempotent = true) { db, me, body ->
                    attempts.record(me.id)
                    val id = db.connectTrainer(me.id, body.string("code"))
                    buildJsonObject { put("relationships_id", publicRelationshipId(id)) }
                }
            }
        }
    }
}

private fun Invitation?.response() =
    buildJsonObject {
        val invitation = this@response
        put(
            "invitation",
            if (invitation == null) {
                JsonNull
            } else {
                buildJsonObject {
                    put("code", invitation.code)
                    put("expires_on", invitation.expiresOn.toString())
                }
            },
        )
    }

// Предпросмотр и подключение расходуют один лимит на клиента в рамках экземпляра приложения.
private class InvitationAttempts {
    private var minute = 0L
    private val counts = mutableMapOf<Long, Int>()

    @Synchronized
    fun record(client: Long) {
        val now = Instant.now().epochSecond / 60
        if (minute != now) {
            minute = now
            counts.clear()
        }
        val count = counts[client] ?: 0
        if (count >= 30) fail(429, "TOO_MANY_ATTEMPTS", "Слишком много попыток. Попробуйте через минуту.")
        counts[client] = count + 1
    }
}

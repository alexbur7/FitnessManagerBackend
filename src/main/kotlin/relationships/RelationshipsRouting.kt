package relationships

import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.Application
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.serialization.json.encodeToJsonElement
import relationships.models.response.ClientProfileResponse
import relationships.models.response.CoachProfileResponse
import relationships.models.response.RelationshipClientsResponse
import relationships.models.response.RelationshipCoachesResponse
import relationships.models.response.RelationshipTrainersResponse
import relationships.models.response.TrainerProfileResponse
import ru.alexbur.backend.base.errors.FitnessManagerErrors
import ru.alexbur.backend.base.errors.createBadRequestError
import ru.alexbur.backend.base.success.toSuccess
import ru.alexbur.backend.base.utils.DEFAULT_LIMIT
import ru.alexbur.backend.base.utils.DEFAULT_OFFSET
import ru.alexbur.backend.base.utils.getUserId
import ru.alexbur.backend.di.BaseModule
import ru.alexbur.backend.events.service.EventService
import ru.alexbur.backend.mobile.fail
import ru.alexbur.backend.mobile.invalid
import ru.alexbur.backend.mobile.mobile
import ru.alexbur.backend.mobile.publicRelationshipId
import ru.alexbur.backend.mobile.relationshipId
import ru.alexbur.backend.mobile.relationshipMissing
import ru.alexbur.backend.profile.data.ProfileType
import ru.alexbur.backend.profile.service.ProfileService
import ru.alexbur.backend.relationships.service.RelationshipRow
import ru.alexbur.backend.relationships.service.RelationshipsService
import ru.alexbur.backend.relationships.service.relationships
import java.time.LocalDate
import java.time.Period

internal fun Application.configureRelationshipsRouting(
    service: RelationshipsService,
    profileService: ProfileService,
    eventService: EventService,
) {
    routing {
        authenticate("auth-jwt") {
            get("/relationships/clients") {
                val params = call.request.queryParameters
                call.mobile(ProfileType.COACH) { db, me, _ ->
                    val page =
                        db.relationships(
                            me.id,
                            me.role,
                            query = params["query"].orEmpty(),
                            limit = params.limit(),
                            offset = params.offset(),
                        )
                    BaseModule.json.encodeToJsonElement(
                        RelationshipClientsResponse(page.total, page.rows.map { it.client() }),
                    )
                }
            }

            get("/relationships/clients/{relationships_id}") {
                val id = call.parameters["relationships_id"]
                call.mobile(ProfileType.COACH) { db, me, _ ->
                    val row =
                        db.relationships(me.id, me.role, relationshipId(id)).rows.singleOrNull()
                            ?: relationshipMissing(me.role)
                    BaseModule.json.encodeToJsonElement(row.client(LocalDate.now(me.zone)))
                }
            }

            get("/relationships/trainers") {
                val params = call.request.queryParameters
                call.mobile(ProfileType.CLIENT) { db, me, _ ->
                    val page =
                        db.relationships(
                            me.id,
                            me.role,
                            query = params["query"].orEmpty(),
                            limit = params.limit(),
                            offset = params.offset(),
                        )
                    BaseModule.json.encodeToJsonElement(
                        RelationshipTrainersResponse(page.total, page.rows.map { it.trainer() }),
                    )
                }
            }

            get("/relationships/trainers/{relationships_id}") {
                val id = call.parameters["relationships_id"]
                call.mobile(ProfileType.CLIENT) { db, me, _ ->
                    val row =
                        db.relationships(me.id, me.role, relationshipId(id)).rows.singleOrNull()
                            ?: relationshipMissing(me.role)
                    BaseModule.json.encodeToJsonElement(row.trainer(detail = true))
                }
            }

            get("/relationships/coaches") {
                val userId = call.getUserId() ?: return@get
                val typeProfile = profileService.getTypeProfile(userId)
                if (typeProfile != ProfileType.CLIENT) {
                    call.respond(
                        HttpStatusCode.Forbidden,
                        createBadRequestError(FitnessManagerErrors.INVALID_PROFILE_TYPE),
                    )
                    return@get
                }
                val coaches = service.getCoachesByClientId(clientId = userId)
                val relationshipIds = coaches.map { it.relationshipId }
                val remainingCounts = eventService.getRemainingCountsByRelationshipIds(relationshipIds = relationshipIds)
                call.respond(
                    HttpStatusCode.OK,
                    RelationshipCoachesResponse(
                        coaches =
                            coaches.map { coach ->
                                CoachProfileResponse(
                                    relationshipId = coach.relationshipId,
                                    firstName = coach.firstName,
                                    lastName = coach.lastName,
                                    remainingCount = remainingCounts.getOrDefault(key = coach.relationshipId, defaultValue = 0),
                                )
                            },
                    ).toSuccess(RelationshipCoachesResponse.serializer()),
                )
            }
        }
    }
}

private fun Parameters.limit(): Int =
    get("limit")?.let {
        it.toIntOrNull()?.takeIf { n -> n > 0 } ?: invalid("Размер страницы должен быть положительным целым числом.")
    } ?: DEFAULT_LIMIT

private fun Parameters.offset(): Int =
    get("offset")?.let {
        it.toIntOrNull()?.takeIf { n -> n >= 0 } ?: invalid("Смещение должно быть целым числом от нуля.")
    } ?: DEFAULT_OFFSET

internal fun RelationshipRow.client(today: LocalDate? = null): ClientProfileResponse {
    val detail = today != null
    if (detail) {
        val missing =
            buildList {
                if (firstName.isNullOrBlank()) add("имя")
                if (lastName.isNullOrBlank()) add("фамилия")
                if (birthDate == null) add("дата рождения")
                if (heightCm == null) add("рост")
                if (weightGrams == null) add("вес")
            }
        if (missing.isNotEmpty()) {
            fail(400, "CLIENT_PROFILE_INCOMPLETE", "В карточке клиента не хватает данных: ${missing.joinToString()}.")
        }
    }
    return ClientProfileResponse(
        publicRelationshipId(id),
        firstName.orEmpty(),
        lastName.orEmpty(),
        remaining,
        status =
            when {
                remaining <= 5 -> if (detail) "Пора предложить продление!" else "Мало"
                !detail && remaining >= 20 -> "Новый"
                else -> null
            },
        weightKg = if (detail) weightGrams?.div(1000.0) else null,
        heightCm = if (detail) heightCm else null,
        age = if (today != null) Period.between(birthDate, today).years else null,
        since = if (detail) since.toString() else null,
    )
}

internal fun RelationshipRow.trainer(detail: Boolean = false): TrainerProfileResponse {
    if (detail && (firstName.isNullOrBlank() || lastName.isNullOrBlank())) {
        fail(400, "TRAINER_PROFILE_INCOMPLETE", "Тренер ещё не указал имя и фамилию для карточки.")
    }
    return TrainerProfileResponse(
        publicRelationshipId(id),
        firstName.orEmpty(),
        lastName.orEmpty(),
        completed,
        since = if (detail) since.toString() else null,
        remaining = if (detail) remaining else null,
        status = if (detail && remaining <= 5) "Пора продлить!" else null,
    )
}

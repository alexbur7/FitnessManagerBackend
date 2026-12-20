package ru.alexbur.backend.history_weight

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import ru.alexbur.backend.base.errors.FitnessManagerErrors
import ru.alexbur.backend.base.errors.createBadRequestError
import ru.alexbur.backend.base.success.toSuccess
import ru.alexbur.backend.base.utils.DEFAULT_LIMIT
import ru.alexbur.backend.base.utils.DEFAULT_OFFSET
import ru.alexbur.backend.base.utils.getUserId
import ru.alexbur.backend.history_weight.mappers.HistoryWeightMapper
import ru.alexbur.backend.history_weight.models.request.HistoryWeightUpdateRequest
import ru.alexbur.backend.history_weight.models.response.HistoryWeightResponse
import ru.alexbur.backend.history_weight.models.response.HistoryWeightsResponse
import ru.alexbur.backend.history_weight.service.HistoryWeight
import ru.alexbur.backend.history_weight.service.HistoryWeightService
import ru.alexbur.backend.mobile.fail
import ru.alexbur.backend.relationships.service.RelationshipsService

internal fun Application.configureHistoryWeightRouting(
    service: HistoryWeightService,
    relationshipsService: RelationshipsService,
    mapper: HistoryWeightMapper,
) {
    routing {
        authenticate("auth-jwt") {
            put("/history-weight/{id}") {
                val userId = call.getUserId() ?: return@put
                val id = call.parameters["id"]?.toLongOrNull()
                val historyWeight = getHistoryWeight(id, service) ?: return@put
                if (!relationshipsService.hasRelationship(coachId = userId, clientId = historyWeight.clientId)) {
                    call.respond(HttpStatusCode.Forbidden, createBadRequestError(FitnessManagerErrors.EDITING_IS_PROHIBITED))
                    return@put
                }
                val request = call.receive<HistoryWeightUpdateRequest>()
                if (request.weightGm !in 100..999_900) {
                    fail(422, "INVALID_MEASUREMENT", "Укажите вес от 0,1 до 999,9 кг.")
                }
                val isUpdated = service.update(historyWeight.id, request.weightGm)
                if (!isUpdated) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        createBadRequestError(FitnessManagerErrors.DONT_EDITING_WEIGHT),
                    )
                    return@put
                }
                val response =
                    mapper
                        .map(historyWeight.copy(weightGm = request.weightGm))
                        .toSuccess(HistoryWeightResponse.serializer())
                call.respond(HttpStatusCode.OK, response)
            }

            delete("/history-weight/{id}") {
                val userId = call.getUserId() ?: return@delete
                val id = call.parameters["id"]?.toLongOrNull()
                val historyWeight = getHistoryWeight(id, service) ?: return@delete
                if (!relationshipsService.hasRelationship(coachId = userId, clientId = historyWeight.clientId)) {
                    call.respond(HttpStatusCode.Forbidden, createBadRequestError(FitnessManagerErrors.EDITING_IS_PROHIBITED))
                    return@delete
                }
                val isDeleted = service.delete(historyWeight.id)
                if (!isDeleted) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        createBadRequestError(FitnessManagerErrors.DONT_DELETED_WEIGHT),
                    )
                    return@delete
                }
                call.respond(HttpStatusCode.OK)
            }

            get("/history-weight/{clientId}") {
                val userId = call.getUserId() ?: return@get
                val id = call.parameters["clientId"]?.toLongOrNull()
                if (id == null) {
                    call.respond(HttpStatusCode.BadRequest, createBadRequestError(FitnessManagerErrors.UNKNOWN_ID))
                    return@get
                }
                if (!relationshipsService.hasRelationship(coachId = userId, clientId = id)) {
                    call.respond(HttpStatusCode.Forbidden, createBadRequestError(FitnessManagerErrors.EDITING_IS_PROHIBITED))
                    return@get
                }
                val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: DEFAULT_LIMIT
                val offset = call.request.queryParameters["offset"]?.toIntOrNull() ?: DEFAULT_OFFSET

                val data = service.getWeightByClientId(id, limit, offset)
                val response = mapper.map(data).toSuccess(HistoryWeightsResponse.serializer())
                call.respond(HttpStatusCode.OK, response)
            }
        }
    }
}

private suspend fun RoutingContext.getHistoryWeight(
    id: Long?,
    service: HistoryWeightService,
): HistoryWeight? {
    if (id == null) {
        call.respond(HttpStatusCode.BadRequest, createBadRequestError(FitnessManagerErrors.UNKNOWN_ID))
        return null
    }
    val historyWeight = service.getById(id)
    if (historyWeight == null) {
        call.respond(
            HttpStatusCode.BadRequest,
            createBadRequestError(FitnessManagerErrors.UNKNOWN_HISTORY_WEIGHT),
        )
        return null
    }
    return historyWeight
}

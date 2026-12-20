package ru.alexbur.backend.events

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import ru.alexbur.backend.base.errors.FitnessManagerErrors
import ru.alexbur.backend.base.errors.createBadRequestError
import ru.alexbur.backend.base.success.toSuccess
import ru.alexbur.backend.base.utils.getUserId
import ru.alexbur.backend.di.BaseModule
import ru.alexbur.backend.events.mapper.EventMapper
import ru.alexbur.backend.events.models.request.EventCreateRequest
import ru.alexbur.backend.events.models.request.EventGetByTimeRequest
import ru.alexbur.backend.events.models.response.EventByTimeResponse
import ru.alexbur.backend.events.models.response.EventResponse
import ru.alexbur.backend.events.service.CalendarService
import ru.alexbur.backend.events.service.Event
import ru.alexbur.backend.events.service.EventService
import ru.alexbur.backend.mobile.invalid
import ru.alexbur.backend.mobile.mobile
import ru.alexbur.backend.profile.data.ProfileType
import java.time.DateTimeException

internal fun Application.configureEventRouting(
    mapper: EventMapper,
    eventService: EventService,
) {
    routing {
        authenticate("auth-jwt") {
            post("/event/create") {
                call.saveEvent(mapper)
            }

            post("/event/get-by-time") {
                val userId = call.getUserId() ?: return@post
                val request = call.receive<EventGetByTimeRequest>()
                val result =
                    eventService.readByTime(
                        coachId = userId,
                        startTime = request.startTime,
                        endTime = request.endTime,
                    )
                val response =
                    EventByTimeResponse(
                        activities = result.map { data -> mapper.map(data) },
                    ).toSuccess(EventByTimeResponse.serializer())
                call.respond(HttpStatusCode.OK, response)
            }

            get("/event/{id}") {
                val userId = call.getUserId() ?: return@get
                val id = call.parameters["id"]?.toLongOrNull()
                if (id == null) {
                    call.respond(HttpStatusCode.BadRequest, createBadRequestError(FitnessManagerErrors.UNKNOWN_ID))
                    return@get
                }
                val data = getEvent(eventService, id, userId) ?: return@get
                sendEventResponse(mapper, data)
            }

            put("/event/{id}") {
                val id = call.parameters["id"]?.toLongOrNull() ?: invalid("Проверьте номер тренировки.")
                call.saveEvent(mapper, id)
            }

            delete("/event/{id}") {
                val userId = call.getUserId() ?: return@delete
                val id = call.parameters["id"]?.toLongOrNull()
                if (id == null) {
                    call.respond(HttpStatusCode.BadRequest, createBadRequestError(FitnessManagerErrors.UNKNOWN_ID))
                    return@delete
                }
                val isDeleted = eventService.delete(id = id, coachId = userId)
                if (!isDeleted) {
                    call.respond(HttpStatusCode.BadRequest, createBadRequestError(FitnessManagerErrors.ERROR_DELETE))
                    return@delete
                }
                call.respond(HttpStatusCode.OK)
            }
        }
    }
}

private suspend fun RoutingContext.sendEventResponse(
    mapper: EventMapper,
    data: Event,
) {
    val response = mapper.map(data).toSuccess(EventResponse.serializer())
    call.respond(HttpStatusCode.OK, response)
}

private suspend fun RoutingContext.getEvent(
    service: EventService,
    id: Long,
    userId: Long,
): Event? {
    val data = service.readById(id = id, coachId = userId)
    if (data == null) {
        call.respond(HttpStatusCode.BadRequest, createBadRequestError(FitnessManagerErrors.UNKNOWN_EVENT))
        return null
    }
    return data
}

private suspend fun RoutingCall.saveEvent(
    mapper: EventMapper,
    editId: Long? = null,
) {
    mobile(ProfileType.COACH) { db, me, body ->
        val request =
            try {
                BaseModule.json.decodeFromJsonElement<EventCreateRequest>(body)
            } catch (_: SerializationException) {
                invalid("Проверьте параметры тренировки.")
            } catch (_: DateTimeException) {
                invalid("Проверьте дату и время тренировки.")
            }
        val item = mapper.map(request)
        val id = CalendarService(db, me).save(listOf(item), "Тренировка", editId).single()
        val event = Event(id, item.startTime, item.endTime, item.isCancelled, item.comment, item.relationshipId)
        BaseModule.json.encodeToJsonElement(mapper.map(event))
    }
}

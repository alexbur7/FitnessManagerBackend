package ru.alexbur.backend.events

import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.*
import ru.alexbur.backend.di.BaseModule
import ru.alexbur.backend.events.models.response.*
import ru.alexbur.backend.events.service.Appointment
import ru.alexbur.backend.events.service.CalendarService
import ru.alexbur.backend.mobile.*
import ru.alexbur.backend.profile.data.ProfileType
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter

internal fun Application.configureCalendarRouting() {
    routing {
        authenticate("auth-jwt") {
            post("/calendar/appointments") {
                call.mobile(null) { db, me, body ->
                    val role =
                        when (body.string("role")) {
                            "client" -> ProfileType.CLIENT
                            "trainer" -> ProfileType.COACH
                            else -> invalid("Укажите роль тренера или клиента.")
                        }
                    if (role != me.role) forbidden()
                    val first = parseDay(body.string("start_date")) ?: invalid("Проверьте дату начала периода.")
                    val last = parseDay(body.string("end_date")) ?: invalid("Проверьте дату окончания периода.")
                    if (first > last) invalid("Дата начала периода позже даты окончания. Проверьте выбранные даты.")
                    val zone = parseZone(body.string("time_zone")) ?: invalid("Проверьте часовой пояс.")
                    val rows = CalendarService(db, me).schedule(first, last, zone)
                    val now = Instant.now()
                    val appointments =
                        rows.map {
                            val start = it.start.atZone(zone)
                            AppointmentResponse(
                                id = it.id,
                                relationshipId = publicRelationshipId(it.relationshipId),
                                date = start.toLocalDate().toString(),
                                day = start.dayOfMonth,
                                time = start.format(timeFormat),
                                endTime = it.end.atZone(zone).format(timeFormat),
                                title = it.title,
                                client = it.client,
                                trainer = it.trainer,
                                status = it.status(now),
                            )
                        }
                    buildJsonObject { put("appointments", BaseModule.json.encodeToJsonElement(appointments)) }
                }
            }

            post("/calendar/appointments/create") {
                call.mobile(ProfileType.COACH, idempotent = true) { db, me, body ->
                    val draft = appointmentDraft(body)
                    val ids = CalendarService(db, me).save(draft.events, draft.title)
                    BaseModule.json.encodeToJsonElement(
                        CreatedAppointmentsResponse(ids, publicRelationshipId(draft.relationshipId), draft.dates),
                    )
                }
            }

            daySchedule("clients", ProfileType.COACH)
            daySchedule("trainers", ProfileType.CLIENT)
        }
    }
}

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")

private fun Appointment.status(now: Instant) = if (now >= start && now < end) "ACTIVE" else "SOON"

private fun Route.daySchedule(
    collection: String,
    role: ProfileType,
) {
    get("/relationships/$collection/{relationships_id}/trainings") {
        val relationship = call.parameters["relationships_id"]
        val date = call.request.queryParameters["date"]
        call.mobile(role) { db, me, _ ->
            val day = parseDay(date) ?: fail(400, "INVALID_DATE", "Укажите дату тренировки в формате ГГГГ-ММ-ДД.")
            val rows = CalendarService(db, me).schedule(day, day, me.zone, relationshipId(relationship))
            val now = Instant.now()
            val trainings =
                rows.map {
                    TrainingResponse(
                        id = it.id,
                        start = it.start.atZone(me.zone).format(timeFormat),
                        end = it.end.atZone(me.zone).format(timeFormat),
                        minutes = Duration.between(it.start, it.end).toMinutes(),
                        title = it.title,
                        status = it.status(now),
                    )
                }
            buildJsonObject { put("trainings", BaseModule.json.encodeToJsonElement(trainings)) }
        }
    }
}

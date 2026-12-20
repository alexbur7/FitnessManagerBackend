package ru.alexbur.backend.events

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import ru.alexbur.backend.events.service.EventCreate
import ru.alexbur.backend.mobile.fail
import ru.alexbur.backend.mobile.integer
import ru.alexbur.backend.mobile.parseDay
import ru.alexbur.backend.mobile.relationshipId
import ru.alexbur.backend.mobile.string
import java.sql.Timestamp
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.time.temporal.TemporalAdjusters

private val zones = ZoneId.getAvailableZoneIds()
private val clockFormat = Regex("[0-9]{2}:[0-9]{2}")

internal fun parseZone(value: String): ZoneId? = if (value in zones) ZoneId.of(value) else null

internal data class AppointmentDraft(
    val relationshipId: Long,
    val title: String,
    val dates: List<String>,
    val events: List<EventCreate>,
)

private fun invalidAppointment(message: String): Nothing = fail(422, "INVALID_APPOINTMENT", message)

internal fun appointmentDraft(body: JsonObject): AppointmentDraft {
    val relationship = relationshipId(body.string("relationships_id"))
    val title = body.string("title").trim()
    if (title.isEmpty()) invalidAppointment("Укажите название тренировки.")
    if (body.integer("duration_minutes") != 60) invalidAppointment("Тренировка должна длиться 60 минут.")
    val zone = parseZone(body.string("time_zone")) ?: invalidAppointment("Проверьте часовой пояс.")
    val time = body.string("start_time")
    val start =
        try {
            if (!clockFormat.matches(time)) invalidAppointment("Укажите время в формате ЧЧ:ММ.")
            LocalTime.parse(time)
        } catch (_: DateTimeParseException) {
            invalidAppointment("Проверьте время начала тренировки.")
        }
    if (start.hour >= 23) invalidAppointment("Тренировка должна начинаться до 23:00.")

    val rawDates = body["dates"] as? JsonArray ?: invalidAppointment("Укажите дни тренировок.")
    if (rawDates.size !in 1..7) invalidAppointment("Выберите от одного до семи дней.")
    val dates =
        rawDates.map { value ->
            parseDay((value as? JsonPrimitive)?.content) ?: invalidAppointment("Проверьте даты тренировок.")
        }
    val monday = dates.first().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    if (dates.distinct().size != dates.size || dates.any { it !in monday..monday.plusDays(6) }) {
        invalidAppointment("Выберите разные дни одной недели.")
    }
    val events =
        dates.map { day ->
            val from = day.atTime(start)
            val until = from.plusHours(1)
            // При переводе часов локальная граница может исчезнуть или обозначать два разных момента.
            val startOffset = zone.rules.getValidOffsets(from).singleOrNull()
            val endOffset = zone.rules.getValidOffsets(until).singleOrNull()
            if (startOffset == null || startOffset != endOffset) {
                invalidAppointment("В выбранной зоне в это время переводят часы. Выберите другое время.")
            }
            EventCreate(
                Timestamp.from(from.toInstant(startOffset)),
                Timestamp.from(until.toInstant(startOffset)),
                comment = null,
                relationshipId = relationship,
                isCancelled = false,
            )
        }
    return AppointmentDraft(relationship, title, dates.map { it.toString() }, events)
}

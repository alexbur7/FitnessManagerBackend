package ru.alexbur.backend.mobile

import java.time.LocalDate
import java.time.format.DateTimeParseException

internal fun parseDay(value: String?): LocalDate? {
    if (value == null || value.length != 10) return null
    return try {
        LocalDate.parse(value).takeIf { it.year in 1..9999 }
    } catch (_: DateTimeParseException) {
        null
    }
}

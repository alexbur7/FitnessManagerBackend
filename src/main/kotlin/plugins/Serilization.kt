package ru.alexbur.backend.plugins

import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import ru.alexbur.backend.di.BaseModule

fun Application.configureSerialization() {
    install(ContentNegotiation) {
        json(BaseModule.json)
    }
}

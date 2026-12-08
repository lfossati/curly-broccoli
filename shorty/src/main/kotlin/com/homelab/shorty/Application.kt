package com.homelab.shorty

import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import redis.clients.jedis.RedisClient
import java.security.SecureRandom

@Serializable
data class ShortenRequest(val url: String)

@Serializable
data class ShortenResponse(val code: String, val shortUrl: String, val targetUrl: String)

@Serializable
data class HealthResponse(val status: String, val env: String, val pod: String)

@Serializable
data class ErrorResponse(val error: String)

private val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
private val random = SecureRandom()

private fun randomCode(length: Int): String =
    (1..length).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")

fun Application.module() {
    val redisHost = System.getenv("REDIS_HOST") ?: "localhost"
    val redisPort = System.getenv("REDIS_PORT")?.toIntOrNull() ?: 6379
    val baseUrl = System.getenv("BASE_URL") ?: "http://localhost:8080"
    val ttlSeconds = System.getenv("URL_TTL_SECONDS")?.toLongOrNull() ?: 86400L
    val codeLength = System.getenv("CODE_LENGTH")?.toIntOrNull() ?: 6
    val envName = System.getenv("APP_ENV") ?: "local"
    val podName = System.getenv("HOSTNAME") ?: "unknown"

    val redis = RedisClient.create(redisHost, redisPort)

    install(ContentNegotiation) { json() }

    routing {
        get("/healthz") {
            try {
                if (redis.ping() == "PONG") {
                    call.respond(HealthResponse("ok", envName, podName))
                } else {
                    call.respond(HttpStatusCode.ServiceUnavailable, ErrorResponse("redis_unhealthy"))
                }
            } catch (e: Exception) {
                call.respond(HttpStatusCode.ServiceUnavailable, ErrorResponse(e.message ?: "error"))
            }
        }

        post("/shorten") {
            val req = call.receive<ShortenRequest>()
            if (!req.url.startsWith("http://") && !req.url.startsWith("https://")) {
                call.respond(HttpStatusCode.BadRequest, ErrorResponse("URL must start with http:// or https://"))
                return@post
            }
            val code = randomCode(codeLength)
            redis.setex("short:$code", ttlSeconds, req.url)
            call.respond(
                HttpStatusCode.Created,
                ShortenResponse(code = code, shortUrl = "$baseUrl/$code", targetUrl = req.url)
            )
        }

        get("/{code}") {
            val code = call.parameters["code"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val target = redis.get("short:$code")
            if (target != null) {
                call.respondRedirect(target, permanent = false)
            } else {
                call.respond(HttpStatusCode.NotFound, ErrorResponse("Code not found or expired"))
            }
        }
    }
}
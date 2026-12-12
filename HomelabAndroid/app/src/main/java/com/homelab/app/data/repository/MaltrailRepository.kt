package com.homelab.app.data.repository

import com.homelab.app.data.remote.TlsClientSelector
import com.homelab.app.data.remote.api.MaltrailApi
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class MaltrailCountPoint(
    val timestamp: Long,
    val count: Int
) {
    val apiDate: String
        get() = Instant.ofEpochSecond(timestamp)
            .atZone(ZoneId.systemDefault())
            .toLocalDate()
            .format(DateTimeFormatter.ISO_LOCAL_DATE)

    val displayDate: String
        get() = displayDateFormatter.format(
            Instant.ofEpochSecond(timestamp).atZone(ZoneId.systemDefault())
        )

    companion object {
        private val displayDateFormatter: DateTimeFormatter =
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault())
    }
}

data class MaltrailEvent(
    val id: String,
    val timestamp: String?,
    val source: String?,
    val destination: String?,
    val protocolName: String?,
    val trail: String?,
    val severity: String?,
    val sensor: String?,
    val info: String?,
    val rawFields: Map<String, String>
) {
    val title: String
        get() = trail?.takeIf { it.isNotBlank() }
            ?: info?.takeIf { it.isNotBlank() }
            ?: destination?.takeIf { it.isNotBlank() }
            ?: "Maltrail event"

    val route: String
        get() = listOfNotNull(source, destination)
            .filter { it.isNotBlank() }
            .joinToString(" -> ")

    val normalizedSeverity: String
        get() = severity?.lowercase(Locale.ROOT).orEmpty()
}

data class MaltrailSensor(
    val name: String,
    val version: String?,
    val uptimeSeconds: Long?,
    val address: String?,
    val lastSeen: Long?,
    val sent: Long,
    val lost: Long,
    val captured: Long,
    val dropped: Long,
    val isStale: Boolean,
    val isSkewed: Boolean
)

data class MaltrailWriteStatus(
    val dropped: Long,
    val lastError: String?,
    val lastFailed: Long?,
    val failing: Boolean
)

data class MaltrailAlertStatus(
    val sent: Long,
    val dropped: Long,
    val failures: Long,
    val lastError: String?,
    val lastSent: Long?,
    val queued: Long
)

data class MaltrailSensorsOverview(
    val now: Long,
    val staleAfterSeconds: Long,
    val sensors: List<MaltrailSensor>,
    val rejected: List<String>,
    val skewed: List<String>,
    val write: MaltrailWriteStatus?,
    val alert: MaltrailAlertStatus?
) {
    val activeCount: Int get() = sensors.count { !it.isStale }
    val staleCount: Int get() = sensors.count { it.isStale }
    val hasServerIssues: Boolean
        get() = (write?.failing == true) ||
            (write?.dropped ?: 0L) > 0L ||
            (alert?.failures ?: 0L) > 0L ||
            (alert?.dropped ?: 0L) > 0L ||
            rejected.isNotEmpty() ||
            skewed.isNotEmpty()
}

data class MaltrailDashboardData(
    val counts: List<MaltrailCountPoint>,
    val selectedDate: String,
    val events: List<MaltrailEvent>,
    val sensorsOverview: MaltrailSensorsOverview? = null
) {
    val latestCount: Int get() = counts.firstOrNull()?.count ?: 0
    val totalFindings: Int get() = counts.sumOf { it.count }
}

data class MaltrailSummary(
    val latestCount: Int,
    val latestDayLabel: String,
    val totalFindings: Int
)

/** What Maltrail 3.7 hands out before a login: how to derive the proof, and a single-use nonce. */
private data class MaltrailLoginParameters(val salt: ByteArray, val iterations: Int, val nonce: String)

private const val MAX_LOGIN_ITERATIONS = 10_000_000

@Singleton
class MaltrailRepository @Inject constructor(
    private val api: MaltrailApi,
    private val tlsClientSelector: TlsClientSelector
) {

    suspend fun authenticate(
        url: String,
        username: String? = null,
        password: String? = null,
        fallbackUrl: String? = null,
        allowSelfSigned: Boolean = false
    ): String {
        val baseCandidates = listOf(cleanUrl(url), cleanOptionalUrl(fallbackUrl))
            .filterNotNull()
            .distinct()
        val cleanUsername = username?.trim().orEmpty()
        val cleanPassword = password.orEmpty()

        var lastError: Exception? = null
        for (base in baseCandidates) {
            try {
                return if (cleanUsername.isBlank() && cleanPassword.isBlank()) {
                    validateCounts(base, allowSelfSigned)
                    ""
                } else {
                    require(cleanUsername.isNotBlank() && cleanPassword.isNotBlank()) {
                        "Maltrail username and password must both be provided."
                    }
                    val cookie = authenticateAgainst(base, cleanUsername, cleanPassword, allowSelfSigned)
                    validateCounts(base, allowSelfSigned, cookie)
                    cookie
                }
            } catch (error: Exception) {
                lastError = when (error) {
                    is IllegalArgumentException -> error
                    else -> Exception(error.message ?: "Maltrail validation failed.", error)
                }
            }
        }
        throw lastError ?: IllegalStateException("Maltrail validation failed.")
    }

    suspend fun getDashboard(instanceId: String, selectedDate: String? = null): MaltrailDashboardData = coroutineScope {
        val countsDeferred = async { getCounts(instanceId) }
        val sensorsDeferred = async { runCatching { getSensors(instanceId) }.getOrNull() }
        val counts = countsDeferred.await()
        val date = selectedDate?.takeIf { it.isNotBlank() }
            ?: counts.firstOrNull()?.apiDate
            ?: LocalDate.now(ZoneOffset.UTC).format(DateTimeFormatter.ISO_LOCAL_DATE)
        val events = runCatching { getEvents(instanceId, date) }.getOrDefault(emptyList())
        val sensorsOverview = sensorsDeferred.await()
        MaltrailDashboardData(
            counts = counts,
            selectedDate = date,
            events = events,
            sensorsOverview = sensorsOverview
        )
    }

    suspend fun getCounts(instanceId: String): List<MaltrailCountPoint> {
        return parseCounts(api.getCounts(instanceId = instanceId))
    }

    suspend fun getSensors(instanceId: String): MaltrailSensorsOverview? {
        return parseSensors(api.getSensors(instanceId = instanceId))
    }

    suspend fun getEvents(instanceId: String, date: String): List<MaltrailEvent> {
        return parseEvents(api.getEvents(instanceId = instanceId, date = date).string())
    }

    suspend fun getSummary(instanceId: String): MaltrailSummary {
        val counts = getCounts(instanceId)
        val latest = counts.firstOrNull()
        return MaltrailSummary(
            latestCount = latest?.count ?: 0,
            latestDayLabel = latest?.displayDate.orEmpty(),
            totalFindings = counts.sumOf { it.count }
        )
    }

    private suspend fun validateCounts(
        baseUrl: String,
        allowSelfSigned: Boolean,
        cookie: String? = null
    ) = withContext(Dispatchers.IO) {
        val requestBuilder = Request.Builder()
            .url("$baseUrl/counts")
            .get()
            .addHeader("Accept", "application/json")
        if (!cookie.isNullOrBlank()) {
            requestBuilder.addHeader("Cookie", cookie)
        }
        val request = requestBuilder.build()

        tlsClientSelector.forAllowSelfSigned(allowSelfSigned, request.url.toString())
            .newCall(request)
            .execute()
            .use { response ->
                when (response.code) {
                    in 200..399 -> Unit
                    401 -> throw IllegalStateException("Maltrail returned HTTP 401.")
                    else -> throw IllegalStateException("Maltrail returned HTTP ${response.code}.")
                }
            }
    }

    private suspend fun authenticateAgainst(
        baseUrl: String,
        username: String,
        password: String,
        allowSelfSigned: Boolean
    ): String = withContext(Dispatchers.IO) {
        val parameters = fetchLoginParameters(baseUrl, username, allowSelfSigned)
        val form = FormBody.Builder().add("username", username)
        if (parameters != null) {
            form.add("nonce", parameters.nonce)
                .add("proof", createLoginProof(username, password, parameters))
        } else {
            // Maltrail before 3.7 has no parameters step and takes a nonce from the client.
            val nonce = createNonce()
            form.add("nonce", nonce).add("hash", createLoginHash(password, nonce))
        }
        val payload = form.build()

        val request = Request.Builder()
            .url("$baseUrl/login")
            .post(payload)
            .addHeader("Accept", "text/plain")
            .build()

        tlsClientSelector.forAllowSelfSigned(allowSelfSigned, request.url.toString())
            .newCall(request)
            .execute()
            .use { response ->
                when (response.code) {
                    in 200..399 -> extractCookie(response)
                        ?: throw IllegalStateException("Maltrail login succeeded without a session cookie.")
                    401 -> throw IllegalStateException("Maltrail returned HTTP 401.")
                    else -> throw IllegalStateException("Maltrail returned HTTP ${response.code}.")
                }
            }
    }

    /** Null when the server has no parameters step, which means it predates Maltrail 3.7. */
    private fun fetchLoginParameters(
        baseUrl: String,
        username: String,
        allowSelfSigned: Boolean
    ): MaltrailLoginParameters? {
        val url = "$baseUrl/login/params".toHttpUrl().newBuilder()
            .addQueryParameter("username", username)
            .build()
        val request = Request.Builder().url(url).get().addHeader("Accept", "application/json").build()

        return tlsClientSelector.forAllowSelfSigned(allowSelfSigned, request.url.toString())
            .newCall(request)
            .execute()
            .use { response ->
                // An older Maltrail answers 401 or 404 here. Any other failure is a real one.
                if (response.code == 401 || response.code == 404) return@use null
                check(response.isSuccessful) { "Maltrail returned HTTP ${response.code}." }
                val body = response.body?.string() ?: return@use null
                val json = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                    ?: return@use null
                if ("salt" !in json) return@use null
                parseLoginParameters(json)
            }
    }

    private fun parseLoginParameters(json: JsonObject): MaltrailLoginParameters {
        val salt = runCatching {
            json.stringOrNull("salt").orEmpty().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }.getOrNull()
        val iterations = json.stringOrNull("iterations")?.toIntOrNull()
        val nonce = json.stringOrNull("nonce")
        check(salt != null && salt.isNotEmpty() && iterations in 1..MAX_LOGIN_ITERATIONS && nonce != null) {
            "Maltrail returned invalid login parameters."
        }
        return MaltrailLoginParameters(salt, iterations!!, nonce)
    }

    /** The proof of Maltrail's core/password.py: SCRAM's ClientKey XOR ClientSignature. */
    private fun createLoginProof(
        username: String,
        password: String,
        parameters: MaltrailLoginParameters
    ): String {
        val spec = PBEKeySpec(sha256(password).toCharArray(), parameters.salt, parameters.iterations, 256)
        val salted = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val clientKey = hmacSha256(salted, "Client Key")
        val storedKey = MessageDigest.getInstance("SHA-256").digest(clientKey)
        val signature = hmacSha256(storedKey, "$username:${parameters.nonce}")
        return clientKey.indices.joinToString("") { index ->
            "%02x".format((clientKey[index].toInt() xor signature[index].toInt()) and 0xff)
        }
    }

    private fun hmacSha256(key: ByteArray, message: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
    }

    private fun parseCounts(element: JsonElement): List<MaltrailCountPoint> {
        val source = when (element) {
            is JsonObject -> {
                val nested = element["counts"] ?: element["data"] ?: element["results"]
                nested as? JsonObject ?: element
            }
            else -> return emptyList()
        }

        return source.mapNotNull { (key, value) ->
            val timestamp = key.toLongOrNull() ?: return@mapNotNull null
            val count = value.intValueOrNull() ?: return@mapNotNull null
            MaltrailCountPoint(timestamp = timestamp, count = count)
        }.sortedByDescending { it.timestamp }
    }

    private fun parseEvents(raw: String): List<MaltrailEvent> {
        val jsonEvents = runCatching { parseEvents(Json.parseToJsonElement(raw)) }.getOrDefault(emptyList())
        return jsonEvents.ifEmpty { parseTextEvents(raw) }
    }

    private fun parseEvents(element: JsonElement): List<MaltrailEvent> {
        return extractObjectArray(element, "events", "data", "items", "results").mapIndexed { index, obj ->
            val raw = obj.toFlatStringMap()
            val timestamp = obj.stringOrNull("timestamp", "time", "datetime", "date")
            val source = obj.stringOrNull("src_ip", "source_ip", "source", "src", "client", "ip")
            val destination = obj.stringOrNull("dst_ip", "destination_ip", "destination", "dst", "server", "host")
            val protocol = obj.stringOrNull("proto", "protocol", "protocolName")
            val trail = obj.stringOrNull("trail", "indicator", "ioc", "signature", "threat")
            val severity = obj.stringOrNull("severity", "level", "priority", "risk")
            val sensor = obj.stringOrNull("sensor", "sensor_name", "node")
            val info = obj.stringOrNull("info", "message", "description", "details")
            MaltrailEvent(
                id = obj.stringOrNull("id", "event_id", "uid")
                    ?: "$timestamp|$source|$destination|$trail|$index",
                timestamp = timestamp,
                source = source,
                destination = destination,
                protocolName = protocol,
                trail = trail,
                severity = severity,
                sensor = sensor,
                info = info,
                rawFields = raw
            )
        }
    }

    private fun parseTextEvents(raw: String): List<MaltrailEvent> {
        return raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .mapIndexedNotNull { index, line ->
                val parts = splitLogLine(line)
                if (parts.size < 10) {
                    return@mapIndexedNotNull MaltrailEvent(
                        id = "raw-$index-${line.hashCode()}",
                        timestamp = null,
                        source = null,
                        destination = null,
                        protocolName = null,
                        trail = null,
                        severity = null,
                        sensor = null,
                        info = line,
                        rawFields = mapOf("raw" to line)
                    )
                }

                val hasSplitTimestamp = parts.getOrNull(0)?.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) == true &&
                    parts.getOrNull(1)?.contains(":") == true
                val offset = if (hasSplitTimestamp) 1 else 0
                val timestamp = if (hasSplitTimestamp) "${parts[0]} ${parts[1]}" else parts[0]
                val sensor = parts.getOrNull(1 + offset)
                val source = parts.getOrNull(2 + offset)
                val sourcePort = parts.getOrNull(3 + offset)
                val destination = parts.getOrNull(4 + offset)
                val destinationPort = parts.getOrNull(5 + offset)
                val protocol = parts.getOrNull(6 + offset)
                val trailType = parts.getOrNull(7 + offset)
                val trail = parts.getOrNull(8 + offset)
                val info = parts.drop(9 + offset).joinToString(" ").ifBlank { null }
                val rawFields = linkedMapOf(
                    "timestamp" to timestamp,
                    "sensor" to sensor,
                    "src_ip" to source,
                    "src_port" to sourcePort,
                    "dst_ip" to destination,
                    "dst_port" to destinationPort,
                    "protocol" to protocol,
                    "type" to trailType,
                    "trail" to trail,
                    "info" to info
                ).mapNotNull { (key, value) -> value?.takeIf { it.isNotBlank() }?.let { key to it } }.toMap()

                MaltrailEvent(
                    id = "$timestamp|$source|$destination|$trail|$index",
                    timestamp = timestamp,
                    source = source,
                    destination = destination,
                    protocolName = protocol,
                    trail = trail,
                    severity = inferSeverity(info, trailType),
                    sensor = sensor,
                    info = info,
                    rawFields = rawFields
                )
            }
            .toList()
    }

    private fun splitLogLine(line: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var escaping = false

        for (char in line) {
            when {
                escaping -> {
                    current.append(char)
                    escaping = false
                }
                char == '\\' && inQuotes -> escaping = true
                char == '"' -> inQuotes = !inQuotes
                char.isWhitespace() && !inQuotes -> {
                    if (current.isNotEmpty()) {
                        result += current.toString()
                        current.clear()
                    }
                }
                else -> current.append(char)
            }
        }

        if (current.isNotEmpty()) {
            result += current.toString()
        }
        return result
    }

    private fun inferSeverity(info: String?, trailType: String?): String? {
        val value = "${info.orEmpty()} ${trailType.orEmpty()}".lowercase(Locale.ROOT)
        return when {
            "malware" in value || "ransom" in value || "trojan" in value -> "high"
            "malicious" in value || "attack" in value || "scanner" in value -> "medium"
            "suspicious" in value -> "low"
            else -> null
        }
    }

    private fun extractObjectArray(element: JsonElement, vararg keys: String): List<JsonObject> {
        when (element) {
            is JsonArray -> return element.mapNotNull { it as? JsonObject }
            is JsonObject -> {
                for (key in keys) {
                    when (val candidate = element[key]) {
                        is JsonArray -> return candidate.mapNotNull { it as? JsonObject }
                        is JsonObject -> {
                            val nested = extractObjectArray(candidate, *keys)
                            if (nested.isNotEmpty()) return nested
                        }
                        else -> Unit
                    }
                }
                val objectValues = element.values.mapNotNull { it as? JsonObject }
                if (objectValues.isNotEmpty() && objectValues.size == element.size) return objectValues
            }
            else -> Unit
        }
        return emptyList()
    }

    private fun JsonElement.intValueOrNull(): Int? {
        return when (this) {
            is JsonPrimitive -> intOrNull ?: contentOrNull?.toDoubleOrNull()?.toInt()
            else -> null
        }
    }

    private fun JsonElement.longValueOrNull(): Long? {
        return when (this) {
            is JsonPrimitive -> longOrNull ?: contentOrNull?.toDoubleOrNull()?.toLong()
            else -> null
        }
    }

    private fun JsonObject.longOrNull(vararg keys: String): Long? {
        for (key in keys) {
            val value = this[key] ?: continue
            val parsed = value.longValueOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun JsonObject.booleanOrNull(vararg keys: String): Boolean? {
        for (key in keys) {
            val value = this[key] as? JsonPrimitive ?: continue
            value.booleanOrNull?.let { return it }
            when (value.contentOrNull?.lowercase(Locale.ROOT)) {
                "true", "1" -> return true
                "false", "0" -> return false
            }
        }
        return null
    }

    private fun JsonObject.stringList(key: String): List<String> {
        val array = this[key] as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.takeIf { it.isNotBlank() }
                is JsonObject -> item.stringOrNull("sensor", "name", "address", "id", "reason")
                    ?: item.toFlatStringMap().entries.joinToString(", ") { "${it.key}=${it.value}" }.ifBlank { null }
                else -> null
            }
        }
    }

    internal fun parseSensors(element: JsonElement): MaltrailSensorsOverview? {
        val obj = element as? JsonObject ?: return null
        val sensorsArray = obj["sensors"] as? JsonArray ?: return null
        val now = obj.longOrNull("now") ?: (System.currentTimeMillis() / 1000L)
        val staleAfter = obj.longOrNull("stale_after") ?: 900L
        val rejected = obj.stringList("rejected")
        val skewed = obj.stringList("skewed")
        val skewedSet = skewed.toSet()

        val sensors = sensorsArray.mapNotNull { item ->
            val sensorObj = item as? JsonObject ?: return@mapNotNull null
            val name = sensorObj.stringOrNull("sensor", "name", "id") ?: return@mapNotNull null
            val lastSeen = sensorObj.longOrNull("last_seen")?.takeIf { it > 0L }
            val isStale = if (lastSeen != null && now > 0L && staleAfter > 0L) {
                (now - lastSeen) > staleAfter
            } else {
                lastSeen == null
            }
            MaltrailSensor(
                name = name,
                version = sensorObj.stringOrNull("version"),
                uptimeSeconds = sensorObj.longOrNull("uptime")?.takeIf { it >= 0L },
                address = sensorObj.stringOrNull("address"),
                lastSeen = lastSeen,
                sent = sensorObj.longOrNull("sent") ?: 0L,
                lost = sensorObj.longOrNull("lost") ?: 0L,
                captured = sensorObj.longOrNull("captured") ?: 0L,
                dropped = sensorObj.longOrNull("dropped") ?: 0L,
                isStale = isStale,
                isSkewed = name in skewedSet
            )
        }.sortedWith(compareBy<MaltrailSensor> { it.isStale }.thenBy { it.name.lowercase(Locale.ROOT) })

        val writeObj = obj["write"] as? JsonObject
        val write = writeObj?.let {
            MaltrailWriteStatus(
                dropped = it.longOrNull("dropped") ?: 0L,
                lastError = it.stringOrNull("last_error"),
                lastFailed = it.longOrNull("last_failed")?.takeIf { ts -> ts > 0L },
                failing = it.booleanOrNull("failing") ?: false
            )
        }

        val alertObj = obj["alert"] as? JsonObject
        val alert = alertObj?.let {
            MaltrailAlertStatus(
                sent = it.longOrNull("sent") ?: 0L,
                dropped = it.longOrNull("dropped") ?: 0L,
                failures = it.longOrNull("failures") ?: 0L,
                lastError = it.stringOrNull("last_error"),
                lastSent = it.longOrNull("last_sent")?.takeIf { ts -> ts > 0L },
                queued = it.longOrNull("queued") ?: 0L
            )
        }

        return MaltrailSensorsOverview(
            now = now,
            staleAfterSeconds = staleAfter,
            sensors = sensors,
            rejected = rejected,
            skewed = skewed,
            write = write,
            alert = alert
        )
    }

    private fun JsonObject.stringOrNull(vararg keys: String): String? {
        for (key in keys) {
            val value = this[key] ?: continue
            when (value) {
                is JsonPrimitive -> value.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
                is JsonObject -> value.stringOrNull("name", "id", "value", "text")?.let { return it }
                is JsonArray -> value.firstOrNull()?.let { first ->
                    when (first) {
                        is JsonPrimitive -> first.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
                        is JsonObject -> first.stringOrNull("name", "id", "value", "text")?.let { return it }
                        else -> Unit
                    }
                }
                is JsonNull -> Unit
            }
        }
        return null
    }

    private fun JsonObject.toFlatStringMap(): Map<String, String> {
        return mapNotNull { (key, value) ->
            val text = when (value) {
                is JsonPrimitive -> value.contentOrNull
                is JsonObject -> value.stringOrNull("name", "id", "value", "text")
                is JsonArray -> value.joinToString(", ") { item ->
                    when (item) {
                        is JsonPrimitive -> item.contentOrNull.orEmpty()
                        is JsonObject -> item.stringOrNull("name", "id", "value", "text").orEmpty()
                        else -> ""
                    }
                }.ifBlank { null }
                is JsonNull -> null
            }
            text?.takeIf { it.isNotBlank() }?.let { key to it }
        }.toMap()
    }

    private fun cleanUrl(raw: String): String {
        var clean = raw.trim()
        clean = clean.trimEnd { it == ')' || it == ']' || it == '}' || it == ',' || it == ';' }
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            clean = "https://$clean"
        }
        return clean.replace(Regex("/+$"), "")
    }

    private fun cleanOptionalUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        return if (value.isBlank()) null else cleanUrl(value)
    }

    private fun extractCookie(response: Response): String? {
        return response.headers("Set-Cookie")
            .firstOrNull()
            ?.substringBefore(';')
            ?.trim()
            ?.ifBlank { null }
    }

    private fun createNonce(): String {
        val bytes = ByteArray(16)
        java.security.SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun createLoginHash(password: String, nonce: String): String {
        return sha256("${sha256(password)}$nonce")
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

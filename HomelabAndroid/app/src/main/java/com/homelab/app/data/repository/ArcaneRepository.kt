package com.homelab.app.data.repository

import com.homelab.app.data.remote.TlsClientSelector
import com.homelab.app.data.remote.api.ArcaneApi
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Request
import retrofit2.HttpException

data class ArcaneEnvironment(
    val id: String,
    val name: String,
    val apiUrl: String?,
    val status: String,
    val enabled: Boolean,
    val connected: Boolean,
    val dockerVersion: String?,
    val agentVersion: String?
) {
    val isOnline: Boolean
        get() = status.equals("online", ignoreCase = true) || connected
}

data class ArcaneContainer(
    val id: String,
    val name: String,
    val image: String,
    val state: String,
    val status: String,
    val hasUpdate: Boolean,
    val portsSummary: String?
) {
    val isRunning: Boolean
        get() = state.equals("running", ignoreCase = true)
}

data class ArcaneProject(
    val id: String,
    val name: String,
    val status: String,
    val runningCount: Int,
    val serviceCount: Int,
    val path: String?,
    val isArchived: Boolean
) {
    val isRunning: Boolean
        get() = status.equals("running", ignoreCase = true) ||
            (serviceCount > 0 && runningCount >= serviceCount)
}

data class ArcaneDashboardData(
    val environments: List<ArcaneEnvironment>,
    val selectedEnvironmentId: String,
    val containers: List<ArcaneContainer>,
    val projects: List<ArcaneProject>,
    val runningContainers: Int,
    val stoppedContainers: Int,
    val totalContainers: Int
)

data class ArcaneSummary(
    val runningContainers: Int,
    val totalContainers: Int,
    val environmentCount: Int
)

@Singleton
class ArcaneRepository @Inject constructor(
    private val api: ArcaneApi,
    private val tlsClientSelector: TlsClientSelector
) {

    suspend fun authenticate(
        url: String,
        apiKey: String,
        fallbackUrl: String? = null,
        allowSelfSigned: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        require(cleanKey.isNotBlank()) { "Arcane API key is required." }

        val candidates = listOf(cleanUrl(url), cleanOptionalUrl(fallbackUrl))
            .filterNotNull()
            .distinct()

        var lastError: Exception? = null
        for (base in candidates) {
            try {
                validateApiKey(base, cleanKey, allowSelfSigned)
                return@withContext
            } catch (error: Exception) {
                lastError = error
            }
        }
        throw lastError ?: IllegalStateException("Arcane validation failed.")
    }

    suspend fun getSummary(instanceId: String): ArcaneSummary = coroutineScope {
        val environments = fetchEnvironments(instanceId)
        val targetIds = if (environments.isEmpty()) {
            listOf("0")
        } else {
            environments.map { it.id }.distinct()
        }

        val results = targetIds.map { envId ->
            async {
                try {
                    Result.success(fetchContainers(instanceId, envId))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }.awaitAll()

        val successes = results.mapNotNull { it.getOrNull() }
        if (successes.isEmpty()) {
            throw results.firstNotNullOfOrNull { it.exceptionOrNull() }
                ?: IllegalStateException("Failed to fetch Arcane containers.")
        }

        var totalRunning = 0
        var totalContainers = 0
        for ((containers, counts) in successes) {
            totalRunning += counts?.first ?: containers.count { it.isRunning }
            totalContainers += counts?.second ?: containers.size
        }

        ArcaneSummary(
            runningContainers = totalRunning,
            totalContainers = totalContainers,
            environmentCount = environments.size
        )
    }

    suspend fun getDashboard(
        instanceId: String,
        selectedEnvironmentId: String? = null
    ): ArcaneDashboardData = coroutineScope {
        val environments = fetchEnvironments(instanceId)
        val envId = selectedEnvironmentId?.takeIf { id -> environments.any { it.id == id } }
            ?: environments.firstOrNull { it.isOnline }?.id
            ?: environments.firstOrNull()?.id
            ?: "0"

        val containersDeferred = async { fetchContainers(instanceId, envId) }
        val projectsDeferred = async { runCatching { fetchProjects(instanceId, envId) }.getOrDefault(emptyList()) }

        val (containers, counts) = containersDeferred.await()
        val projects = projectsDeferred.await()

        val running = counts?.first ?: containers.count { it.isRunning }
        val total = counts?.second ?: containers.size
        val stopped = (total - running).coerceAtLeast(0)

        ArcaneDashboardData(
            environments = environments,
            selectedEnvironmentId = envId,
            containers = containers,
            projects = projects,
            runningContainers = running,
            stoppedContainers = stopped,
            totalContainers = total
        )
    }

    suspend fun performContainerAction(
        instanceId: String,
        environmentId: String,
        containerId: String,
        action: String
    ) {
        withAgentFallback(
            agentCall = { api.postAgentContainerAction(instanceId = instanceId, envId = environmentId, containerId = containerId, action = action).close() },
            envCall = { api.postEnvironmentContainerAction(instanceId = instanceId, envId = environmentId, containerId = containerId, action = action).close() }
        )
    }

    suspend fun performProjectAction(
        instanceId: String,
        environmentId: String,
        projectId: String,
        action: String
    ) {
        when (action.lowercase(Locale.ROOT)) {
            "up", "redeploy", "pull" -> {
                withAgentFallback(
                    agentCall = { api.deployAgentProject(instanceId = instanceId, envId = environmentId, projectId = projectId, action = action).close() },
                    envCall = { api.deployEnvironmentProject(instanceId = instanceId, envId = environmentId, projectId = projectId, action = action).close() }
                )
            }
            else -> {
                withAgentFallback(
                    agentCall = { api.postAgentProjectAction(instanceId = instanceId, envId = environmentId, projectId = projectId, action = action).close() },
                    envCall = { api.postEnvironmentProjectAction(instanceId = instanceId, envId = environmentId, projectId = projectId, action = action).close() }
                )
            }
        }
    }

    private suspend fun fetchEnvironments(instanceId: String): List<ArcaneEnvironment> {
        val json = withAgentFallback(
            agentCall = { api.getAgents(instanceId = instanceId) },
            envCall = { api.getEnvironments(instanceId = instanceId) }
        )
        return parseEnvironments(json)
    }

    private suspend fun fetchContainers(
        instanceId: String,
        envId: String
    ): Pair<List<ArcaneContainer>, Pair<Int, Int>?> {
        val json = withAgentFallback(
            agentCall = { api.getAgentContainers(instanceId = instanceId, envId = envId) },
            envCall = { api.getEnvironmentContainers(instanceId = instanceId, envId = envId) }
        )
        return parseContainers(json)
    }

    private suspend fun fetchProjects(instanceId: String, envId: String): List<ArcaneProject> {
        val json = withAgentFallback(
            agentCall = { api.getAgentProjects(instanceId = instanceId, envId = envId) },
            envCall = { api.getEnvironmentProjects(instanceId = instanceId, envId = envId) }
        )
        return parseProjects(json)
    }

    private suspend fun <T> withAgentFallback(
        agentCall: suspend () -> T,
        envCall: suspend () -> T
    ): T {
        return try {
            agentCall()
        } catch (error: HttpException) {
            if (error.code() == 404) envCall() else throw error
        }
    }

    private fun validateApiKey(baseUrl: String, apiKey: String, allowSelfSigned: Boolean) {
        val paths = listOf("/api/agents?limit=1", "/api/environments?limit=1")
        var lastError: Exception? = null
        for (path in paths) {
            val request = Request.Builder()
                .url("$baseUrl$path")
                .get()
                .addHeader("Accept", "application/json")
                .addHeader("X-API-Key", apiKey)
                .build()

            tlsClientSelector.forAllowSelfSigned(allowSelfSigned, request.url.toString())
                .newCall(request)
                .execute()
                .use { response ->
                    when (response.code) {
                        in 200..299 -> return
                        401, 403 -> throw IllegalStateException("Arcane returned HTTP ${response.code}.")
                        404 -> lastError = IllegalStateException("Arcane endpoint not found (${response.code}).")
                        else -> throw IllegalStateException("Arcane returned HTTP ${response.code}.")
                    }
                }
        }
        throw lastError ?: IllegalStateException("Arcane validation failed.")
    }

    internal fun parseEnvironments(element: JsonElement): List<ArcaneEnvironment> {
        return extractDataArray(element).mapNotNull { obj ->
            val id = obj.stringOrNull("id") ?: return@mapNotNull null
            val name = obj.stringOrNull("name") ?: "Environment $id"
            val hostInfo = obj["hostInfo"] as? JsonObject
            ArcaneEnvironment(
                id = id,
                name = name,
                apiUrl = obj.stringOrNull("apiUrl"),
                status = obj.stringOrNull("status") ?: "unknown",
                enabled = obj.booleanOrNull("enabled") ?: true,
                connected = obj.booleanOrNull("connected") ?: false,
                dockerVersion = hostInfo?.stringOrNull("dockerVersion"),
                agentVersion = hostInfo?.stringOrNull("agentVersion")
            )
        }
    }

    internal fun parseContainers(element: JsonElement): Pair<List<ArcaneContainer>, Pair<Int, Int>?> {
        val root = element as? JsonObject
        val countsObj = root?.get("counts") as? JsonObject
        val counts = countsObj?.let { c ->
            val running = c.intOrNull("runningContainers", "running")
            val total = c.intOrNull("totalContainers", "total")
            if (running != null && total != null) running to total else null
        }

        val containers = extractDataArray(element).mapNotNull { obj ->
            val id = obj.stringOrNull("id") ?: return@mapNotNull null
            val namesArray = obj["names"] as? JsonArray
            val rawName = namesArray?.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull }
                ?: obj.stringOrNull("name")
                ?: id.take(12)
            val cleanName = rawName.removePrefix("/")
            val state = obj.stringOrNull("state") ?: "unknown"
            val status = obj.stringOrNull("status") ?: state
            val updateInfo = obj["updateInfo"] as? JsonObject
            val hasUpdate = updateInfo?.booleanOrNull("hasUpdate") ?: false
            val portsSummary = (obj["ports"] as? JsonArray)
                ?.mapNotNull { portEl ->
                    val portObj = portEl as? JsonObject ?: return@mapNotNull null
                    val pub = portObj.intOrNull("publicPort", "PublicPort")
                    val priv = portObj.intOrNull("privatePort", "PrivatePort")
                    when {
                        pub != null && priv != null -> "$pub:$priv"
                        priv != null -> "$priv"
                        else -> null
                    }
                }
                ?.distinct()
                ?.take(3)
                ?.joinToString(", ")
                ?.ifBlank { null }

            ArcaneContainer(
                id = id,
                name = cleanName,
                image = obj.stringOrNull("image") ?: "",
                state = state,
                status = status,
                hasUpdate = hasUpdate,
                portsSummary = portsSummary
            )
        }.sortedWith(compareByDescending<ArcaneContainer> { it.isRunning }.thenBy { it.name.lowercase(Locale.ROOT) })

        return containers to counts
    }

    internal fun parseProjects(element: JsonElement): List<ArcaneProject> {
        return extractDataArray(element).mapNotNull { obj ->
            val id = obj.stringOrNull("id") ?: return@mapNotNull null
            val name = obj.stringOrNull("name", "composeName", "dirName") ?: id
            ArcaneProject(
                id = id,
                name = name,
                status = obj.stringOrNull("status") ?: "unknown",
                runningCount = obj.intOrNull("runningCount") ?: 0,
                serviceCount = obj.intOrNull("serviceCount") ?: 0,
                path = obj.stringOrNull("relativePath", "path"),
                isArchived = obj.booleanOrNull("isArchived") ?: false
            )
        }.filterNot { it.isArchived }
            .sortedWith(compareByDescending<ArcaneProject> { it.isRunning }.thenBy { it.name.lowercase(Locale.ROOT) })
    }

    private fun extractDataArray(element: JsonElement): List<JsonObject> {
        return when (element) {
            is JsonArray -> element.mapNotNull { it as? JsonObject }
            is JsonObject -> {
                val data = element["data"] as? JsonArray ?: element["items"] as? JsonArray
                data?.mapNotNull { it as? JsonObject }.orEmpty()
            }
            else -> emptyList()
        }
    }

    private fun JsonObject.stringOrNull(vararg keys: String): String? {
        for (key in keys) {
            val value = this[key] as? JsonPrimitive ?: continue
            value.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    private fun JsonObject.intOrNull(vararg keys: String): Int? {
        for (key in keys) {
            val value = this[key] as? JsonPrimitive ?: continue
            value.intOrNull?.let { return it }
            value.contentOrNull?.toIntOrNull()?.let { return it }
        }
        return null
    }

    private fun JsonObject.booleanOrNull(vararg keys: String): Boolean? {
        for (key in keys) {
            val value = this[key]
            if (value == null || value is JsonNull) continue
            val prim = value as? JsonPrimitive ?: continue
            prim.booleanOrNull?.let { return it }
        }
        return null
    }

    private fun cleanUrl(raw: String): String {
        var clean = raw.trim().trimEnd { it == ')' || it == ']' || it == '}' || it == ',' || it == ';' }
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            clean = "https://$clean"
        }
        return clean.replace(Regex("/+$"), "")
    }

    private fun cleanOptionalUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        return if (value.isBlank()) null else cleanUrl(value)
    }
}

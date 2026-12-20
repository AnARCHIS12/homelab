package com.homelab.app.data.remote.api

import kotlinx.serialization.json.JsonElement
import okhttp3.ResponseBody
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

interface ArcaneApi {

    @GET("api/agents")
    suspend fun getAgents(
        @Header("X-Homelab-Service") service: String = "Arcane",
        @Header("X-Homelab-Instance-Id") instanceId: String,
        @Query("limit") limit: Int = 50
    ): JsonElement

    @GET("api/environments")
    suspend fun getEnvironments(
        @Header("X-Homelab-Service") service: String = "Arcane",
        @Header("X-Homelab-Instance-Id") instanceId: String,
        @Query("limit") limit: Int = 50
    ): JsonElement

    @GET("api/agents/{envId}/containers")
    suspend fun getAgentContainers(
        @Header("X-Homelab-Service") service: String = "Arcane",
        @Header("X-Homelab-Instance-Id") instanceId: String,
        @Path("envId") envId: String,
        @Query("limit") limit: Int = 200
    ): JsonElement

    @GET("api/environments/{envId}/containers")
    suspend fun getEnvironmentContainers(
        @Header("X-Homelab-Service") service: String = "Arcane",
        @Header("X-Homelab-Instance-Id") instanceId: String,
        @Path("envId") envId: String,
        @Query("limit") limit: Int = 200
    ): JsonElement

    @POST("api/agents/{envId}/containers/{containerId}")
    suspend fun postAgentContainerAction(
        @Header("X-Homelab-Service") service: String = "Arcane",
        @Header("X-Homelab-Instance-Id") instanceId: String,
        @Path("envId") envId: String,
        @Path("containerId") containerId: String,
        @Query("action") action: String
    ): ResponseBody

    @POST("api/environments/{envId}/containers/{containerId}")
    suspend fun postEnvironmentContainerAction(
        @Header("X-Homelab-Service") service: String = "Arcane",
        @Header("X-Homelab-Instance-Id") instanceId: String,
        @Path("envId") envId: String,
        @Path("containerId") containerId: String,
        @Query("action") action: String
    ): ResponseBody

    @GET("api/agents/{envId}/projects")
    suspend fun getAgentProjects(
        @Header("X-Homelab-Service") service: String = "Arcane",
        @Header("X-Homelab-Instance-Id") instanceId: String,
        @Path("envId") envId: String,
        @Query("limit") limit: Int = 100
    ): JsonElement

    @GET("api/environments/{envId}/projects")
    suspend fun getEnvironmentProjects(
        @Header("X-Homelab-Service") service: String = "Arcane",
        @Header("X-Homelab-Instance-Id") instanceId: String,
        @Path("envId") envId: String,
        @Query("limit") limit: Int = 100
    ): JsonElement

    @POST("api/agents/{envId}/projects/{projectId}/deploy")
    suspend fun deployAgentProject(
        @Header("X-Homelab-Service") service: String = "Arcane",
        @Header("X-Homelab-Instance-Id") instanceId: String,
        @Path("envId") envId: String,
        @Path("projectId") projectId: String,
        @Query("action") action: String
    ): ResponseBody

    @POST("api/environments/{envId}/projects/{projectId}/deploy")
    suspend fun deployEnvironmentProject(
        @Header("X-Homelab-Service") service: String = "Arcane",
        @Header("X-Homelab-Instance-Id") instanceId: String,
        @Path("envId") envId: String,
        @Path("projectId") projectId: String,
        @Query("action") action: String
    ): ResponseBody

    @POST("api/agents/{envId}/projects/{projectId}")
    suspend fun postAgentProjectAction(
        @Header("X-Homelab-Service") service: String = "Arcane",
        @Header("X-Homelab-Instance-Id") instanceId: String,
        @Path("envId") envId: String,
        @Path("projectId") projectId: String,
        @Query("action") action: String
    ): ResponseBody

    @POST("api/environments/{envId}/projects/{projectId}")
    suspend fun postEnvironmentProjectAction(
        @Header("X-Homelab-Service") service: String = "Arcane",
        @Header("X-Homelab-Instance-Id") instanceId: String,
        @Path("envId") envId: String,
        @Path("projectId") projectId: String,
        @Query("action") action: String
    ): ResponseBody
}

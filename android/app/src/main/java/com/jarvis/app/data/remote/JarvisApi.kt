package com.jarvis.app.data.remote

import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST

interface JarvisApi {
    @GET("health")
    suspend fun health(): HealthDto

    @POST("chat")
    suspend fun chat(
        @Header("Authorization") authorization: String,
        @Body body: ChatRequest,
    ): ChatResponse
}

package com.jarvis.app.data.remote

import okhttp3.MultipartBody
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Path

interface JarvisApi {
    @GET("health")
    suspend fun health(): HealthDto

    @POST("chat")
    suspend fun chat(
        @Header("Authorization") authorization: String,
        @Body body: ChatRequest,
    ): ChatResponse

    @Multipart
    @POST("documents/ingest")
    suspend fun ingestDocument(
        @Header("Authorization") authorization: String,
        @Part file: MultipartBody.Part,
    ): IngestResponse

    @GET("documents/{id}")
    suspend fun documentStatus(
        @Header("Authorization") authorization: String,
        @Path("id") id: String,
    ): DocumentStatusResponse
}

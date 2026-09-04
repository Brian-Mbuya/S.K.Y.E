package com.jarvis.app.data.remote

import retrofit2.http.GET

interface JarvisApi {
    @GET("health")
    suspend fun health(): HealthDto
}

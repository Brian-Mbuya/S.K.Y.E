package com.jarvis.app.data.remote

import kotlinx.serialization.Serializable

@Serializable
data class HealthDto(val status: String, val version: String)

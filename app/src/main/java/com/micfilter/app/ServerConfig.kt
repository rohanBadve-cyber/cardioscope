package com.micfilter.app

import android.content.Context

object ServerConfig {
    const val DEFAULT_HOST = "13.201.245.106"

    fun getHost(ctx: Context): String = DEFAULT_HOST
    
    fun setHost(ctx: Context, ip: String) {
        // Disabled since we securely use the Elastic IP
    }

    fun tokenUrl(ctx: Context)  = "http://$DEFAULT_HOST:3000"
    fun livekitUrl(ctx: Context) = "ws://$DEFAULT_HOST:7880"
    fun aiUrl(ctx: Context)      = "http://$DEFAULT_HOST:5001"

    // Room name (must match server.js)
    const val ROOM_NAME = "stethoscope-room"

    // Identities
    const val IDENTITY_PATIENT = "patient"
    const val IDENTITY_DOCTOR  = "doctor"
}

package com.micfilter.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.livekit.android.AudioOptions
import io.livekit.android.AudioType
import io.livekit.android.LiveKit
import io.livekit.android.LiveKitOverrides
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.track.CameraPosition
import io.livekit.android.room.track.LocalVideoTrackOptions
import io.livekit.android.room.track.VideoPreset169
import io.livekit.android.renderer.SurfaceViewRenderer
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class DoctorCallActivity : AppCompatActivity() {

    private val TAG = "DoctorCallActivity"
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var room: Room? = null

    private lateinit var surfaceRemote: SurfaceViewRenderer
    private lateinit var surfaceLocal: SurfaceViewRenderer
    private lateinit var btnEndCall: ImageButton
    private lateinit var btnSpeaker: ImageButton
    private lateinit var btnGoStored: Button
    private lateinit var tvCallStatus: TextView

    private var isSpeakerOn = true   // default: loud speaker ON for video calls

    private val httpClient = OkHttpClient()
    private val handler = Handler(Looper.getMainLooper())
    private var pendingNavigation: android.content.Intent? = null
    private var startedPendingNavigation = false

    companion object { private const val REQ_PERMS = 3001 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_doctor_call)

        surfaceRemote = findViewById(R.id.surfaceRemoteDr)
        surfaceLocal  = findViewById(R.id.surfaceLocalDr)
        btnEndCall    = findViewById(R.id.btnEndCallDr)
        btnSpeaker    = findViewById(R.id.btnSpeakerDr)
        btnGoStored   = findViewById(R.id.btnGoStoredDr)
        tvCallStatus  = findViewById(R.id.tvCallStatusDr)

        // Default: loud speaker ON
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.isSpeakerphoneOn = true
        updateSpeakerButton()

        btnSpeaker.setOnClickListener {
            isSpeakerOn = !isSpeakerOn
            (getSystemService(Context.AUDIO_SERVICE) as AudioManager).isSpeakerphoneOn = isSpeakerOn
            updateSpeakerButton()
        }

        btnEndCall.setOnClickListener { endCall() }
        btnGoStored.setOnClickListener {
            navigateWithMiniCall(android.content.Intent(this, DoctorDashboardActivity::class.java))
        }

        if (checkAllPermissions()) startCall()
        else ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA),
            REQ_PERMS
        )
    }

    private fun checkAllPermissions() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) startCall()
        else { Toast.makeText(this, "Permissions required", Toast.LENGTH_LONG).show(); finish() }
    }

    private fun startCall() {
        tvCallStatus.text = "⟳ Connecting..."
        scope.launch {
            try {
                val token = fetchToken()
                joinRoom(token)
            } catch (e: Exception) {
                Log.e(TAG, "Connection failed: ${e.message}")
                runOnUiThread { tvCallStatus.text = "✗ Failed: ${e.message}" }
            }
        }
    }

    private suspend fun fetchToken(): String = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("identity", ServerConfig.IDENTITY_DOCTOR)
            put("role", "doctor")
        }.toString()
        val req = Request.Builder()
            .url("${ServerConfig.tokenUrl(applicationContext)}/token")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val resp = httpClient.newCall(req).execute()
        JSONObject(resp.body!!.string()).getString("token")
    }

    private suspend fun joinRoom(token: String) {
        val lkRoom = LiveKit.create(
            appContext = applicationContext,
            overrides = LiveKitOverrides(
                audioOptions = AudioOptions(audioOutputType = AudioType.CallAudioType())
            )
        )
        room = lkRoom

        // Initialize and setup Z-order for overlay
        lkRoom.initVideoRenderer(surfaceRemote)
        lkRoom.initVideoRenderer(surfaceLocal)
        surfaceLocal.setZOrderMediaOverlay(true)

        scope.launch {
            lkRoom.events.collect { event ->
                when (event) {
                    is RoomEvent.TrackSubscribed -> {
                        val track = event.track
                        if (track is io.livekit.android.room.track.VideoTrack) {
                            runOnUiThread { track.addRenderer(surfaceRemote); tvCallStatus.text = "● In Call" }
                        }
                    }
                    is RoomEvent.Disconnected -> runOnUiThread { tvCallStatus.text = "✗ Disconnected" }
                    else -> {}
                }
            }
        }

        lkRoom.connect(ServerConfig.livekitUrl(applicationContext), token)
        runOnUiThread { tvCallStatus.text = "● Connected" }

        val videoTrack = lkRoom.localParticipant.createVideoTrack(
            "camera",
            LocalVideoTrackOptions(
                position = CameraPosition.FRONT,
                captureParams = VideoPreset169.H540.capture
            )
        )
        lkRoom.localParticipant.publishVideoTrack(videoTrack)
        videoTrack.addRenderer(surfaceLocal)
        videoTrack.startCapture() // Ensure capture starts
        lkRoom.localParticipant.setMicrophoneEnabled(true)
    }

    private fun endCall() {
        room?.disconnect()
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.isSpeakerphoneOn = false
        am.mode = AudioManager.MODE_NORMAL
        finish()
    }

    private fun updateSpeakerButton() {
        if (isSpeakerOn) {
            btnSpeaker.setImageResource(android.R.drawable.ic_lock_silent_mode_off)
            btnSpeaker.backgroundTintList = ContextCompat.getColorStateList(this, android.R.color.holo_blue_dark)
        } else {
            btnSpeaker.setImageResource(android.R.drawable.ic_lock_silent_mode)
            btnSpeaker.backgroundTintList = ContextCompat.getColorStateList(this, android.R.color.darker_gray)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        room?.disconnect()
    }

    private fun enterPipMode(): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            if (packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                val builder = android.app.PictureInPictureParams.Builder()
                    .setAspectRatio(android.util.Rational(9, 16))
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    builder.setSeamlessResizeEnabled(true)
                }
                val params = builder.build()
                return enterPictureInPictureMode(params)
            }
        }
        return false
    }

    private fun navigateWithMiniCall(intent: android.content.Intent) {
        intent.addFlags(
            android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
        )
        pendingNavigation = intent
        startedPendingNavigation = false
        val entered = enterPipMode()
        if (!entered) {
            pendingNavigation = null
            startActivity(intent)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (pendingNavigation == null) enterPipMode()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            btnEndCall.visibility  = android.view.View.GONE
            btnSpeaker.visibility  = android.view.View.GONE
            btnGoStored.visibility = android.view.View.GONE
            tvCallStatus.visibility = android.view.View.GONE
            if (!startedPendingNavigation) {
                pendingNavigation?.let {
                    startedPendingNavigation = true
                    handler.post {
                        startActivity(it)
                        pendingNavigation = null
                    }
                }
            }
        } else {
            btnEndCall.visibility  = android.view.View.VISIBLE
            btnSpeaker.visibility  = android.view.View.VISIBLE
            btnGoStored.visibility = android.view.View.VISIBLE
            tvCallStatus.visibility = android.view.View.VISIBLE
            startedPendingNavigation = false
        }
    }
}

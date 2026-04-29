package com.micfilter.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioDeviceInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.livekit.android.LiveKit
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.track.CameraPosition
import io.livekit.android.room.track.LocalAudioTrackOptions
import io.livekit.android.room.track.LocalVideoTrackOptions
import io.livekit.android.room.track.VideoPreset169
import io.livekit.android.renderer.SurfaceViewRenderer
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID

class CallDoctorActivity : AppCompatActivity() {

    private val TAG = "CallDoctorActivity"
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // LiveKit room
    private var room: Room? = null
    private var callId: String = UUID.randomUUID().toString()

    // Views
    private lateinit var surfaceRemote: SurfaceViewRenderer
    private lateinit var surfaceLocal: SurfaceViewRenderer
    private lateinit var btnEndCall: ImageButton
    private lateinit var btnSpeaker: ImageButton
    private lateinit var tvCallStatus: TextView
    private lateinit var btnGoListen: Button
    private lateinit var btnGoStored: Button

    private var isSpeakerOn = true   // default: loud speaker ON for video calls

    private val handler = Handler(Looper.getMainLooper())
    private val httpClient = OkHttpClient()
    private var pendingNavigation: android.content.Intent? = null
    private var startedPendingNavigation = false

    companion object {
        private const val REQ_PERMS = 2001
    }

    private lateinit var spinnerInput: Spinner
    private var inputDevices = emptyArray<AudioDeviceInfo>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_call_doctor)

        surfaceRemote  = findViewById(R.id.surfaceRemote)
        surfaceLocal   = findViewById(R.id.surfaceLocal)
        btnEndCall     = findViewById(R.id.btnEndCall)
        btnSpeaker     = findViewById(R.id.btnSpeaker)
        tvCallStatus   = findViewById(R.id.tvCallStatus)
        spinnerInput   = findViewById(R.id.spinnerInputDevice)

        btnGoListen = findViewById(R.id.btnGoListen)
        btnGoStored = findViewById(R.id.btnGoStored)

        populateInputDevices()

        // Default: loudspeaker ON for video call
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.isSpeakerphoneOn = true
        updateSpeakerButton()

        btnSpeaker.setOnClickListener {
            isSpeakerOn = !isSpeakerOn
            (getSystemService(Context.AUDIO_SERVICE) as AudioManager).isSpeakerphoneOn = isSpeakerOn
            updateSpeakerButton()
        }

        btnEndCall.setOnClickListener { endCall() }
        
        btnGoListen.setOnClickListener { navigateWithMiniCall(android.content.Intent(this, MainActivity::class.java)) }
        btnGoStored.setOnClickListener { navigateWithMiniCall(android.content.Intent(this, RecordingsActivity::class.java)) }

        if (checkAllPermissions()) startCall() else requestAllPermissions()
    }

    // ── Permissions ────────────────────────────────────────────────────────────

    private fun checkAllPermissions(): Boolean {
        val perms = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        return perms.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun requestAllPermissions() {
        ActivityCompat.requestPermissions(
            this, arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA), REQ_PERMS
        )
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) startCall()
            else { Toast.makeText(this, "Permissions required for call", Toast.LENGTH_LONG).show(); finish() }
        }
    }

    private fun populateInputDevices() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        inputDevices = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val names = inputDevices.map { it.productName.toString() }.toMutableList()
            .also { it.add(0, "Default (Auto)") }
        spinnerInput.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
    }

    // ── Start call ─────────────────────────────────────────────────────────────

    private fun startCall() {
        tvCallStatus.text = "⟳ Connecting..."
        scope.launch {
            try {
                val token = fetchToken(ServerConfig.IDENTITY_PATIENT)
                notifyCallInitiated()
                joinRoom(token)
            } catch (e: Exception) {
                Log.e(TAG, "Call setup failed: ${e.message}")
                runOnUiThread {
                    tvCallStatus.text = "✗ Failed: ${e.message}"
                    Toast.makeText(this@CallDoctorActivity, "Connection failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private suspend fun fetchToken(identity: String): String = withContext(Dispatchers.IO) {
        val body = JSONObject().apply { put("identity", identity); put("role", "patient") }.toString()
        val req = Request.Builder()
            .url("${ServerConfig.tokenUrl(applicationContext)}/token")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        JSONObject(httpClient.newCall(req).execute().body!!.string()).getString("token")
    }

    private suspend fun notifyCallInitiated() = withContext(Dispatchers.IO) {
        try {
            val body = JSONObject().apply { put("callId", callId); put("patientId", ServerConfig.IDENTITY_PATIENT) }.toString()
            httpClient.newCall(
                Request.Builder().url("${ServerConfig.tokenUrl(applicationContext)}/call/initiate")
                    .post(body.toRequestBody("application/json".toMediaType())).build()
            ).execute().close()
        } catch (e: Exception) { Log.w(TAG, "Call notify: ${e.message}") }
    }

    private suspend fun joinRoom(token: String) {
        // Create room without custom audio constraints
        val lkRoom = LiveKit.create(appContext = applicationContext)
        room = lkRoom

        lkRoom.initVideoRenderer(surfaceRemote)
        lkRoom.initVideoRenderer(surfaceLocal)
        surfaceLocal.setZOrderMediaOverlay(true)

        scope.launch { lkRoom.events.collect { event -> handleRoomEvent(event) } }

        lkRoom.connect(ServerConfig.livekitUrl(applicationContext), token)
        runOnUiThread { tvCallStatus.text = "● Connected" }

        // Camera
        val videoTrack = lkRoom.localParticipant.createVideoTrack(
            "camera",
            LocalVideoTrackOptions(position = CameraPosition.FRONT, captureParams = VideoPreset169.H540.capture)
        )
        lkRoom.localParticipant.publishVideoTrack(videoTrack)
        videoTrack.addRenderer(surfaceLocal)
        videoTrack.startCapture()

        // Publish mic with WebRTC default processing
        val audioTrack = lkRoom.localParticipant.createAudioTrack(
            "mic",
            LocalAudioTrackOptions()
        )
        lkRoom.localParticipant.publishAudioTrack(audioTrack)
        Log.i(TAG, "Audio published with default WebRTC processing")
    }

    private fun handleRoomEvent(event: RoomEvent) {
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

    // ── End call ───────────────────────────────────────────────────────────────

    private fun endCall() {
        scope.launch {
            try {
                val body = JSONObject().apply { put("callId", callId) }.toString()
                withContext(Dispatchers.IO) {
                    httpClient.newCall(
                        Request.Builder().url("${ServerConfig.tokenUrl(applicationContext)}/call/end")
                            .post(body.toRequestBody("application/json".toMediaType())).build()
                    ).execute().close()
                }
            } catch (_: Exception) {}
        }
        room?.disconnect()

        // Restore normal audio mode
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.isSpeakerphoneOn = false
        am.mode = AudioManager.MODE_NORMAL
        finish()
    }

    private fun updateSpeakerButton() {
        if (isSpeakerOn) {
            btnSpeaker.setImageResource(android.R.drawable.ic_lock_silent_mode_off)
            btnSpeaker.backgroundTintList = androidx.core.content.ContextCompat.getColorStateList(this, android.R.color.holo_blue_dark)
        } else {
            btnSpeaker.setImageResource(android.R.drawable.ic_lock_silent_mode)
            btnSpeaker.backgroundTintList = androidx.core.content.ContextCompat.getColorStateList(this, android.R.color.darker_gray)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        handler.removeCallbacksAndMessages(null)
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
            btnGoListen.visibility = android.view.View.GONE
            btnGoStored.visibility = android.view.View.GONE
            tvCallStatus.visibility = android.view.View.GONE
            spinnerInput.visibility = android.view.View.GONE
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
            btnGoListen.visibility = android.view.View.VISIBLE
            btnGoStored.visibility = android.view.View.VISIBLE
            tvCallStatus.visibility = android.view.View.VISIBLE
            spinnerInput.visibility = android.view.View.VISIBLE
            startedPendingNavigation = false
        }
    }
}

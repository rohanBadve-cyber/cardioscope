package com.micfilter.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import android.media.AudioManager
import android.media.AudioDeviceInfo
import android.content.Context
import androidx.core.content.ContextCompat
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.util.Log

class MainActivity : AppCompatActivity() {

    private val TAG = "MainActivity"
    private val engine = AudioEngineJni()

    // States
    private var isEngineRunning = false
    private var isLivePlayback = false
    private var isRecording = false
    private var recordingThread: Thread? = null

    private lateinit var btnStartStop: Button
    private lateinit var tvStatus: TextView
    private lateinit var btnRecord: Button
    private lateinit var btnViewRecordings: Button
    private lateinit var visualizerView: VisualizerView

    // Polling Handler
    private val handler = Handler(Looper.getMainLooper())

    // Devices
    private lateinit var spinnerInputDevice: Spinner
    private lateinit var spinnerOutputDevice: Spinner
    private var inputDevices = emptyArray<AudioDeviceInfo>()
    private var outputDevices = emptyArray<AudioDeviceInfo>()

    companion object {
        private const val REQUEST_PERMISSIONS = 1001

        // DSP values locked — no user control needed
        const val FIXED_HP_HZ = 50f
        const val FIXED_LP_HZ = 250f
        const val FIXED_GAIN  = 4.2f
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Status + start/stop
        btnStartStop      = findViewById(R.id.btnStartStop)
        tvStatus          = findViewById(R.id.tvStatus)
        btnRecord         = findViewById(R.id.btnRecord)
        btnViewRecordings = findViewById(R.id.btnViewRecordings)
        visualizerView    = findViewById(R.id.visualizer)

        // Devices
        spinnerInputDevice  = findViewById(R.id.spinnerInputDevice)
        spinnerOutputDevice = findViewById(R.id.spinnerOutputDevice)
        populateDevices()

        // Push fixed DSP params (no sliders — values are locked)
        pushParams()

        btnStartStop.setOnClickListener {
            if (isLivePlayback) {
                isLivePlayback = false
                updateEngineState()
            } else {
                if (checkPermissions()) showRecordingTipsDialog { isLivePlayback = true; updateEngineState() }
                else requestPermissions()
            }
        }

        btnRecord.setOnClickListener {
            if (isRecording) {
                isRecording = false
                updateEngineState()
            } else {
                if (checkPermissions()) showRecordingTipsDialog { isRecording = true; updateEngineState() }
                else requestPermissions()
            }
        }

        btnViewRecordings.setOnClickListener {
            startActivity(android.content.Intent(this, RecordingsActivity::class.java))
        }

        if (!AudioEngineJni.isNativeAvailable()) {
            val message = "Audio engine unavailable: ${AudioEngineJni.nativeErrorMessage()}"
            Log.e(TAG, message)
            Toast.makeText(this, "This phone is not compatible with live stethoscope mode.", Toast.LENGTH_LONG).show()
            tvStatus.text = "NATIVE AUDIO NOT SUPPORTED"
            btnStartStop.isEnabled = false
            btnRecord.isEnabled = false
            spinnerInputDevice.isEnabled = false
            spinnerOutputDevice.isEnabled = false
        }

        updateEngineState()
        startVisualizerLoop()
    }

    private fun startVisualizerLoop() {
        handler.post(object : Runnable {
            override fun run() {
                if (isEngineRunning && (isLivePlayback || isRecording)) {
                    val peak = engine.getPeakAmplitude()
                    visualizerView.addAmplitude(peak)
                } else {
                    visualizerView.addAmplitude(0f)
                }
                handler.postDelayed(this, 16) // ~60 FPS
            }
        })
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        isLivePlayback = false
        isRecording = false
        updateEngineState()
    }

    // ── Push locked parameters to engine ─────────────────────────────────────

    private fun pushParams() {
        engine.setParams(FIXED_HP_HZ, FIXED_LP_HZ, 0f, FIXED_GAIN)
    }

    // ── Engine & Recording Control ────────────────────────────────────────────

    private fun updateEngineState() {
        val shouldExecute = isLivePlayback || isRecording

        if (!shouldExecute) {
            if (isEngineRunning) {
                engine.stopEngine()
                isEngineRunning = false
            }
            stopRecordingThread()
        } else {
            if (!isEngineRunning) {
                val inDeviceId  = if (spinnerInputDevice.selectedItemPosition > 0)
                    inputDevices[spinnerInputDevice.selectedItemPosition - 1].id else 0
                val outDeviceId = if (spinnerOutputDevice.selectedItemPosition > 0)
                    outputDevices[spinnerOutputDevice.selectedItemPosition - 1].id else 0

                val ok = engine.startEngine(
                    FIXED_HP_HZ, FIXED_LP_HZ,
                    0f, FIXED_GAIN,
                    inDeviceId, outDeviceId
                )
                if (ok) {
                    isEngineRunning = true
                } else {
                    Toast.makeText(this, "Failed to open audio streams", Toast.LENGTH_LONG).show()
                    isLivePlayback = false
                    isRecording = false
                }
            }

            if (isEngineRunning) {
                engine.setLivePlayback(isLivePlayback)
                engine.setRecording(isRecording)

                if (isRecording && recordingThread == null) {
                    startRecordingThread()
                }
            }
        }
        updateStatusUI()
    }

    private fun startRecordingThread() {
        val name = SimpleDateFormat("MMM_dd_HH_mm_ss", Locale.getDefault()).format(Date())
        val file = File(getExternalFilesDir(null), "Heart_$name.wav")

        recordingThread = Thread {
            try {
                val out = FileOutputStream(file)
                val bufferSize = 8192
                val floatArray = FloatArray(bufferSize)

                writeWavHeader(out, 0)
                var totalBytes = 0

                while (isRecording) {
                    val frames = engine.readRecordingData(floatArray, bufferSize)
                    if (frames > 0) {
                        val pcmData = ByteArray(frames * 2)
                        for (i in 0 until frames) {
                            var shortVal = (floatArray[i] * 32767f).toInt()
                            if (shortVal > 32767) shortVal = 32767
                            if (shortVal < -32768) shortVal = -32768
                            pcmData[i * 2]     = (shortVal and 0xFF).toByte()
                            pcmData[i * 2 + 1] = ((shortVal shr 8) and 0xFF).toByte()
                        }
                        out.write(pcmData)
                        totalBytes += frames * 2
                    } else {
                        Thread.sleep(10)
                    }
                }

                out.channel.position(0)
                writeWavHeader(out, totalBytes)
                out.close()

                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Saved to ${file.name}", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
            recordingThread = null
        }
        recordingThread?.start()
    }

    private fun stopRecordingThread() {
        // isRecording is already false — thread self-exits
    }

    private fun writeWavHeader(out: FileOutputStream, totalAudioLen: Int) {
        val totalDataLen   = totalAudioLen + 36
        val longSampleRate = 48000L
        val channels       = 1
        val byteRate       = 16 * 48000 * channels / 8L

        val header = ByteArray(44)
        header[0]  = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        header[4]  = (totalDataLen and 0xff).toByte()
        header[5]  = ((totalDataLen shr 8)  and 0xff).toByte()
        header[6]  = ((totalDataLen shr 16) and 0xff).toByte()
        header[7]  = ((totalDataLen shr 24) and 0xff).toByte()
        header[8]  = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        header[16] = 16; header[17] = 0; header[18] = 0; header[19] = 0
        header[20] = 1;  header[21] = 0
        header[22] = channels.toByte(); header[23] = 0
        header[24] = (longSampleRate and 0xff).toByte()
        header[25] = ((longSampleRate shr 8)  and 0xff).toByte()
        header[26] = ((longSampleRate shr 16) and 0xff).toByte()
        header[27] = ((longSampleRate shr 24) and 0xff).toByte()
        header[28] = (byteRate and 0xff).toByte()
        header[29] = ((byteRate shr 8)  and 0xff).toByte()
        header[30] = ((byteRate shr 16) and 0xff).toByte()
        header[31] = ((byteRate shr 24) and 0xff).toByte()
        header[32] = (channels * 16 / 8).toByte(); header[33] = 0
        header[34] = 16; header[35] = 0
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        header[40] = (totalAudioLen and 0xff).toByte()
        header[41] = ((totalAudioLen shr 8)  and 0xff).toByte()
        header[42] = ((totalAudioLen shr 16) and 0xff).toByte()
        header[43] = ((totalAudioLen shr 24) and 0xff).toByte()
        out.write(header, 0, 44)
    }

    // ── Permissions & Devices ─────────────────────────────────────────────────

    private fun checkPermissions(): Boolean {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return false
        return true
    }

    private fun requestPermissions() {
        val perms = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            perms.add(Manifest.permission.RECORD_AUDIO)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), REQUEST_PERMISSIONS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_PERMISSIONS) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                updateEngineState()
            } else {
                Toast.makeText(this, "Required permissions denied", Toast.LENGTH_SHORT).show()
                isLivePlayback = false
                isRecording = false
                updateEngineState()
            }
        }
    }

    private fun populateDevices() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        inputDevices  = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        outputDevices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val inNames  = inputDevices.map  { it.productName.toString() }.toMutableList().also { it.add(0, "Default (Auto)") }
        val outNames = outputDevices.map { it.productName.toString() }.toMutableList().also { it.add(0, "Default (Auto)") }
        spinnerInputDevice.adapter  = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, inNames)
        spinnerOutputDevice.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, outNames)
    }

    // ── Status UI ─────────────────────────────────────────────────────────────

    private fun updateStatusUI() {
        if (!isEngineRunning) {
            tvStatus.text = "⏸ STOPPED"
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.status_stopped))
        } else {
            if (isLivePlayback && isRecording) tvStatus.text = "▶ LIVE & REC"
            else if (isLivePlayback) tvStatus.text = "▶ LIVE"
            else tvStatus.text = "▶ RECORDING"
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.status_running))
        }

        if (isLivePlayback) {
            btnStartStop.text = "Stop Listening"
            btnStartStop.backgroundTintList = ContextCompat.getColorStateList(this, R.color.btn_stop)
        } else {
            btnStartStop.text = "Listen Live"
            btnStartStop.backgroundTintList = ContextCompat.getColorStateList(this, R.color.btn_start)
        }

        if (isRecording) {
            btnRecord.text = "Stop Recording"
            btnRecord.backgroundTintList = ContextCompat.getColorStateList(this, R.color.btn_stop)
        } else {
            btnRecord.text = "Start Recording"
            btnRecord.backgroundTintList = ContextCompat.getColorStateList(this, R.color.accent_secondary)
        }

        val lockSpinners = isEngineRunning
        spinnerInputDevice.isEnabled  = !lockSpinners
        spinnerOutputDevice.isEnabled = !lockSpinners
    }

    // ── Pre-recording tips dialog ─────────────────────────────────────────────

    private fun showRecordingTipsDialog(onConfirm: () -> Unit) {
        val message = """
            Before recording, please ensure:

            🤫  Sit in a quiet environment — avoid fans, TVs, or talking.

            🪑  Sit upright and remain still during the recording.

            🎙  Plug in the MAONO stethoscope mic firmly into the 3.5mm jack.

            🫀  Place the stethoscope chest piece firmly on your left chest (mitral area).

            🫁  Breathe normally. Avoid deep breaths or speaking.

            ⏱  The recording will last ~10 seconds. Stay completely still.

            Press OK when you are ready to begin.
        """.trimIndent()

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("📋  Recording Checklist")
            .setMessage(message)
            .setPositiveButton("OK, I'm Ready") { _, _ -> onConfirm() }
            .setNegativeButton("Cancel", null)
            .setCancelable(true)
            .show()
    }
}

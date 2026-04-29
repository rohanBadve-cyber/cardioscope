package com.micfilter.app

import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordingsActivity : AppCompatActivity() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val httpClient = OkHttpClient.Builder()
        .callTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private var mediaPlayer: MediaPlayer? = null
    private var currentlyPlayingIndex = -1
    private lateinit var files: Array<File>

    // Player card
    private lateinit var cardPlayer: CardView
    private lateinit var tvPlayerFileName: TextView
    private lateinit var sbPlayer: SeekBar
    private lateinit var tvCurrentTime: TextView
    private lateinit var tvTotalTime: TextView
    private lateinit var btnPlayPause: ImageButton
    private lateinit var btnAnalyseAI: Button
    private lateinit var btnSendToDoctorOffline: Button

    // AI result card
    private lateinit var cardAiResult: CardView
    private lateinit var tvAiPrediction: TextView
    private lateinit var tvAiConfidence: TextView
    private lateinit var pbNormal: ProgressBar
    private lateinit var pbAbnormal: ProgressBar
    private lateinit var tvAiMeta: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var updater: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_recordings)

        cardPlayer           = findViewById(R.id.cardPlayer)
        tvPlayerFileName     = findViewById(R.id.tvPlayerFileName)
        sbPlayer             = findViewById(R.id.sbPlayer)
        tvCurrentTime        = findViewById(R.id.tvCurrentTime)
        tvTotalTime          = findViewById(R.id.tvTotalTime)
        btnPlayPause         = findViewById(R.id.btnPlayPause)
        btnAnalyseAI         = findViewById(R.id.btnAnalyseAI)
        btnSendToDoctorOffline = findViewById(R.id.btnSendToDoctorOffline)

        cardAiResult    = findViewById(R.id.cardAiResult)
        tvAiPrediction  = findViewById(R.id.tvAiPrediction)
        tvAiConfidence  = findViewById(R.id.tvAiConfidence)
        pbNormal        = findViewById(R.id.pbNormal)
        pbAbnormal      = findViewById(R.id.pbAbnormal)
        tvAiMeta        = findViewById(R.id.tvAiMeta)

        val list = findViewById<ListView>(R.id.lvRecordings)
        val dir  = getExternalFilesDir(null)
        files = dir?.listFiles { f -> f.name.endsWith(".wav") } ?: emptyArray()
        files.sortByDescending { it.lastModified() }

        val displayStrings = files.map { file ->
            val dateStr = SimpleDateFormat("MMM dd, yyyy - hh:mm a", Locale.getDefault())
                .format(Date(file.lastModified()))
            val kb = file.length() / 1024
            "❤ ${file.name}\n      $dateStr  |  ${kb} KB"
        }.toMutableList()

        if (displayStrings.isEmpty()) {
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, arrayOf("No recordings yet."))
            return
        }

        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, displayStrings)
        list.setOnItemClickListener { _, _, position, _ ->
            playRecording(position)
            // Hide stale AI result when a new file is selected
            cardAiResult.visibility = View.GONE
        }

        list.setOnItemLongClickListener { _, _, position, _ ->
            val file = files[position]
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Delete Recording")
                .setMessage("Permanently delete \"${file.name}\"?")
                .setPositiveButton("Delete") { _, _ ->
                    if (currentlyPlayingIndex == position) {
                        stopPlayback()
                        cardPlayer.visibility = View.GONE
                        currentlyPlayingIndex = -1
                    }
                    file.delete()
                    Toast.makeText(this, "Deleted ${file.name}", Toast.LENGTH_SHORT).show()
                    // Reload the list
                    files = dir?.listFiles { f -> f.name.endsWith(".wav") } ?: emptyArray()
                    files.sortByDescending { it.lastModified() }
                    val newDisplay = files.map { f ->
                        val dateStr = SimpleDateFormat("MMM dd, yyyy - hh:mm a", Locale.getDefault())
                            .format(Date(f.lastModified()))
                        val kb = f.length() / 1024
                        "❤ ${f.name}\n      $dateStr  |  ${kb} KB"
                    }.toMutableList()
                    if (newDisplay.isEmpty()) {
                        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, arrayOf("No recordings yet."))
                    } else {
                        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, newDisplay)
                    }
                    cardAiResult.visibility = View.GONE
                }
                .setNegativeButton("Cancel", null)
                .show()
            true
        }

        btnPlayPause.setOnClickListener { togglePlayPause() }

        btnAnalyseAI.setOnClickListener {
            if (currentlyPlayingIndex in files.indices) {
                runAiAnalysis(files[currentlyPlayingIndex])
            } else {
                Toast.makeText(this, "Select a recording first", Toast.LENGTH_SHORT).show()
            }
        }

        btnSendToDoctorOffline.setOnClickListener {
            if (currentlyPlayingIndex in files.indices) {
                sendFileToDoctor(files[currentlyPlayingIndex])
            } else {
                Toast.makeText(this, "Select a recording first", Toast.LENGTH_SHORT).show()
            }
        }

        sbPlayer.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) { mediaPlayer?.seekTo(progress); tvCurrentTime.text = formatTime(progress) }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    // ── AI Analysis ───────────────────────────────────────────────────────────

    private fun runAiAnalysis(file: File) {
        btnAnalyseAI.isEnabled = false
        btnAnalyseAI.text = "Analysing..."
        cardAiResult.visibility = View.GONE

        scope.launch(Dispatchers.IO) {
            try {
                val b64 = android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
                val body = JSONObject().apply { put("data", b64) }.toString()
                val resp = httpClient.newCall(
                    Request.Builder()
                        .url("${ServerConfig.aiUrl(applicationContext)}/analyze")
                        .post(body.toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute()
                val json = JSONObject(resp.body!!.string())
                resp.close()

                withContext(Dispatchers.Main) {
                    showAiResult(json)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@RecordingsActivity,
                        "AI server unreachable: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                withContext(Dispatchers.Main) {
                    btnAnalyseAI.isEnabled = true
                    btnAnalyseAI.text = "🔬 AI Analyse"
                }
            }
        }
    }

    private fun showAiResult(json: JSONObject) {
        val prediction   = json.optString("prediction",    "—")
        val probNormal   = json.optDouble("prob_normal",    0.0)
        val probAbnormal = json.optDouble("prob_abnormal",  0.0)
        val confidence   = json.optDouble("confidence_pct", 0.0)
        val durationS    = json.optDouble("duration_s",     0.0)
        val numWindows   = json.optInt("num_windows",       1)

        val isAbnormal = prediction == "Abnormal"
        val emoji = if (isAbnormal) "⚠️  Abnormal" else "✅  Normal"
        val color = if (isAbnormal)
            ContextCompat.getColor(this, R.color.btn_stop)
        else
            ContextCompat.getColor(this, R.color.status_running)

        tvAiPrediction.text = emoji
        tvAiPrediction.setTextColor(color)
        tvAiConfidence.text = "Confidence: ${"%.1f".format(confidence)}%"
        pbNormal.progress   = (probNormal   * 100).toInt()
        pbAbnormal.progress = (probAbnormal * 100).toInt()
        tvAiMeta.text = "${"%.1f".format(durationS)}s recording · $numWindows window(s) analysed"

        cardAiResult.visibility = View.VISIBLE
    }

    // ── Send to Doctor ────────────────────────────────────────────────────────

    private fun sendFileToDoctor(file: File) {
        val btn = btnSendToDoctorOffline
        val originalText = btn.text
        btn.text = "Sending..."
        btn.isEnabled = false

        scope.launch(Dispatchers.IO) {
            try {
                val b64 = android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
                val body = JSONObject().apply {
                    put("patientId", ServerConfig.IDENTITY_PATIENT)
                    put("filename", file.name)
                    put("data", b64)
                }.toString()

                val resp = httpClient.newCall(
                    Request.Builder()
                        .url("${ServerConfig.tokenUrl(applicationContext)}/recording")
                        .post(body.toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute()
                val ok = resp.isSuccessful
                resp.close()

                withContext(Dispatchers.Main) {
                    btn.isEnabled = true
                    if (ok) {
                        btn.text = "✓ Sent!"
                        Toast.makeText(this@RecordingsActivity,
                            "Recording available on Doctor dashboard!", Toast.LENGTH_SHORT).show()
                    } else {
                        btn.text = originalText
                        Toast.makeText(this@RecordingsActivity, "Failed to upload", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    btn.text = originalText
                    btn.isEnabled = true
                    Toast.makeText(this@RecordingsActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ── Playback ──────────────────────────────────────────────────────────────

    private fun playRecording(index: Int) {
        val file = files[index]
        if (currentlyPlayingIndex == index && mediaPlayer != null) { togglePlayPause(); return }

        stopPlayback()
        currentlyPlayingIndex = index

        try {
            mediaPlayer = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                prepare()
                start()
                setOnCompletionListener {
                    btnPlayPause.setImageResource(android.R.drawable.ic_media_play)
                    stopUpdater()
                    sbPlayer.progress = duration
                    tvCurrentTime.text = formatTime(duration)
                }
            }
            cardPlayer.visibility   = View.VISIBLE
            tvPlayerFileName.text   = file.name
            sbPlayer.max            = mediaPlayer?.duration ?: 0
            tvTotalTime.text        = formatTime(mediaPlayer?.duration ?: 0)
            btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)
            startUpdater()
        } catch (e: Exception) {
            Toast.makeText(this, "Error playing audio", Toast.LENGTH_SHORT).show()
        }
    }

    private fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) { mp.pause(); btnPlayPause.setImageResource(android.R.drawable.ic_media_play); stopUpdater() }
        else { mp.start(); btnPlayPause.setImageResource(android.R.drawable.ic_media_pause); startUpdater() }
    }

    private fun stopPlayback() { mediaPlayer?.stop(); mediaPlayer?.release(); mediaPlayer = null; stopUpdater() }

    private fun startUpdater() {
        stopUpdater()
        updater = object : Runnable {
            override fun run() {
                mediaPlayer?.let { if (it.isPlaying) { sbPlayer.progress = it.currentPosition; tvCurrentTime.text = formatTime(it.currentPosition); handler.postDelayed(this, 500) } }
            }
        }
        handler.post(updater!!)
    }

    private fun stopUpdater() { updater?.let { handler.removeCallbacks(it) }; updater = null }

    private fun formatTime(ms: Int): String {
        val s = ms / 1000; return "%02d:%02d".format(s / 60, s % 60)
    }

    override fun onDestroy() { super.onDestroy(); stopPlayback(); scope.cancel() }
}

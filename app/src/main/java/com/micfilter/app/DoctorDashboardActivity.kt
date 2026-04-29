package com.micfilter.app

import android.content.Intent
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

class DoctorDashboardActivity : AppCompatActivity() {

    private val TAG = "DoctorDashboard"
    private val httpClient = OkHttpClient()
    private val handler = Handler(Looper.getMainLooper())

    // Incoming call banner
    private lateinit var cardIncomingCall: CardView
    private lateinit var tvCallerName: TextView
    private lateinit var btnAcceptCall: Button
    private lateinit var btnDeclineCall: Button

    // Recordings list
    private lateinit var rvRecordings: RecyclerView
    private lateinit var tvNoRecordings: TextView

    private var pollingRunnable: Runnable? = null
    private var currentCallId: String? = null

    // Known filenames — to detect new arrivals
    private val knownFilenames = mutableSetOf<String>()
    private var recordingAdapter: RecordingAdapter? = null

    // "Last updated" label
    private lateinit var tvLastUpdated: TextView

    // Playback
    private var mediaPlayer: MediaPlayer? = null
    private var currentlyPlayingFilename: String? = null
    private var updater: Runnable? = null

    // Player UI
    private lateinit var cardPlayer: CardView
    private lateinit var tvPlayerFileName: TextView
    private lateinit var sbPlayer: SeekBar
    private lateinit var tvCurrentTime: TextView
    private lateinit var tvTotalTime: TextView
    private lateinit var btnPlayPause: ImageButton
    private lateinit var btnAnalyseAI: Button

    // AI result UI
    private lateinit var cardAiResultDr: CardView
    private lateinit var tvAiPredictionDr: TextView
    private lateinit var tvAiConfidenceDr: TextView
    private lateinit var pbNormalDr: ProgressBar
    private lateinit var pbAbnormalDr: ProgressBar
    private lateinit var tvAiMetaDr: TextView

    // Current cached file for AI analysis
    private var currentCachedFile: File? = null

    private val aiHttpClient = OkHttpClient.Builder()
        .callTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_doctor_dashboard)

        cardIncomingCall = findViewById(R.id.cardIncomingCall)
        tvCallerName     = findViewById(R.id.tvCallerName)
        btnAcceptCall    = findViewById(R.id.btnAcceptCall)
        btnDeclineCall   = findViewById(R.id.btnDeclineCall)
        rvRecordings     = findViewById(R.id.rvRecordings)
        tvNoRecordings   = findViewById(R.id.tvNoRecordings)

        cardPlayer       = findViewById(R.id.cardPlayer)
        tvPlayerFileName = findViewById(R.id.tvPlayerFileName)
        sbPlayer         = findViewById(R.id.sbPlayer)
        tvCurrentTime    = findViewById(R.id.tvCurrentTime)
        tvTotalTime      = findViewById(R.id.tvTotalTime)
        btnPlayPause     = findViewById(R.id.btnPlayPause)
        tvLastUpdated    = findViewById(R.id.tvLastUpdated)
        btnAnalyseAI     = findViewById(R.id.btnAnalyseAI)

        cardAiResultDr    = findViewById(R.id.cardAiResultDr)
        tvAiPredictionDr  = findViewById(R.id.tvAiPredictionDr)
        tvAiConfidenceDr  = findViewById(R.id.tvAiConfidenceDr)
        pbNormalDr        = findViewById(R.id.pbNormalDr)
        pbAbnormalDr      = findViewById(R.id.pbAbnormalDr)
        tvAiMetaDr        = findViewById(R.id.tvAiMetaDr)

        rvRecordings.layoutManager = LinearLayoutManager(this)
        cardIncomingCall.visibility = View.GONE
        cardPlayer.visibility       = View.GONE
        cardAiResultDr.visibility   = View.GONE

        // Create persistent adapter once
        recordingAdapter = RecordingAdapter(
            onPlay  = { item -> playRecording(item) },
            onDelete = { item -> confirmAndDelete(item) }
        )
        rvRecordings.adapter = recordingAdapter

        btnPlayPause.setOnClickListener { togglePlayPause() }

        btnAnalyseAI.setOnClickListener {
            currentCachedFile?.let { runAiAnalysis(it) }
                ?: Toast.makeText(this, "Select a recording first", Toast.LENGTH_SHORT).show()
        }

        sbPlayer.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    mediaPlayer?.seekTo(progress)
                    tvCurrentTime.text = formatTime(progress)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        btnAcceptCall.setOnClickListener {
            currentCallId?.let { _ ->
                cardIncomingCall.visibility = View.GONE
                val intent = Intent(this, DoctorCallActivity::class.java)
                startActivity(intent)
            }
        }

        btnDeclineCall.setOnClickListener {
            cardIncomingCall.visibility = View.GONE
            currentCallId = null
        }

        startPolling()
        loadRecordings()
    }

    // ── Poll for active calls ──────────────────────────────────────────────
    private fun startPolling() {
        pollingRunnable = object : Runnable {
            override fun run() {
                checkActiveCalls()
                loadRecordings()
                handler.postDelayed(this, 3000)
            }
        }
        handler.post(pollingRunnable!!)
    }

    private fun checkActiveCalls() {
        Thread {
            try {
                val req = Request.Builder()
                    .url("${ServerConfig.tokenUrl(applicationContext)}/call/active")
                    .get().build()
                val resp = httpClient.newCall(req).execute()
                val json = JSONObject(resp.body!!.string())
                val calls = json.getJSONArray("calls")

                runOnUiThread {
                    if (calls.length() > 0) {
                        val call = calls.getJSONObject(0)
                        val newCallId = call.getString("callId")
                        val patientId = call.getString("patientId")

                        if (newCallId != currentCallId) {
                            currentCallId = newCallId
                            tvCallerName.text = "📞 Incoming call from $patientId"
                            cardIncomingCall.visibility = View.VISIBLE
                        }
                    } else {
                        // Call ended externally
                        if (currentCallId != null && cardIncomingCall.visibility == View.VISIBLE) {
                            cardIncomingCall.visibility = View.GONE
                            currentCallId = null
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Poll error: ${e.message}")
            }
        }.start()
    }

    // ── Load recordings list (diff-aware) ─────────────────────────────────
    private fun loadRecordings() {
        Thread {
            try {
                val req = Request.Builder()
                    .url("${ServerConfig.tokenUrl(applicationContext)}/recordings")
                    .get().build()
                val resp = httpClient.newCall(req).execute()
                val json = JSONObject(resp.body!!.string())
                val arr  = json.getJSONArray("recordings")

                val list = mutableListOf<RecordingItem>()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    list.add(RecordingItem(
                        filename   = obj.getString("filename"),
                        patientId  = obj.getString("patientId"),
                        sizeKb     = obj.getLong("sizeBytes") / 1024,
                        modifiedAt = obj.getString("modifiedAt")
                    ))
                }

                // Detect genuinely new files
                val newFilenames = list.map { it.filename }.toSet()
                val hasNew = newFilenames.any { it !in knownFilenames }
                knownFilenames.addAll(newFilenames)

                val now = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                    .format(java.util.Date())

                runOnUiThread {
                    tvLastUpdated.text = "Updated $now  ·  ${list.size} recording(s)"

                    if (list.isEmpty()) {
                        tvNoRecordings.visibility = View.VISIBLE
                        rvRecordings.visibility   = View.GONE
                    } else {
                        tvNoRecordings.visibility = View.GONE
                        rvRecordings.visibility   = View.VISIBLE
                        // Update adapter in-place — no full replace
                        recordingAdapter?.updateData(list)
                        // Scroll to top only when new recordings arrive
                        if (hasNew) rvRecordings.scrollToPosition(0)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Recordings load error: ${e.message}")
                runOnUiThread {
                    tvLastUpdated.text = "⚠ Poll failed — server may be offline"
                }
            }
        }.start()
    }

    // ── Play a recording ───────────────────────────────────────────────────
    private fun playRecording(item: RecordingItem) {
        if (currentlyPlayingFilename == item.filename && mediaPlayer != null) {
            togglePlayPause()
            return
        }

        stopPlayback()
        currentlyPlayingFilename = item.filename
        
        Thread {
            try {
                val req = Request.Builder()
                    .url("${ServerConfig.tokenUrl(applicationContext)}/recording/${item.filename}")
                    .get().build()
                val resp = httpClient.newCall(req).execute()
                val bytes = resp.body!!.bytes()

                // Save to cache
                val cacheFile = File(cacheDir, item.filename)
                cacheFile.writeBytes(bytes)
                currentCachedFile = cacheFile
                cardAiResultDr.visibility = View.GONE

                runOnUiThread {
                    mediaPlayer = MediaPlayer().apply {
                        setDataSource(cacheFile.absolutePath)
                        prepare()
                        start()
                        setOnCompletionListener {
                            btnPlayPause.setImageResource(android.R.drawable.ic_media_play)
                            stopUpdater()
                            sbPlayer.progress = duration
                            tvCurrentTime.text = formatTime(duration)
                        }
                    }
                    
                    cardPlayer.visibility = View.VISIBLE
                    tvPlayerFileName.text = item.filename
                    sbPlayer.max = mediaPlayer?.duration ?: 0
                    tvTotalTime.text = formatTime(mediaPlayer?.duration ?: 0)
                    btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)
                    
                    startUpdater()
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Playback error: ${e.message}", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    private fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) {
            mp.pause()
            btnPlayPause.setImageResource(android.R.drawable.ic_media_play)
            stopUpdater()
        } else {
            mp.start()
            btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)
            startUpdater()
        }
    }

    private fun stopPlayback() {
        mediaPlayer?.stop()
        mediaPlayer?.release()
        mediaPlayer = null
        stopUpdater()
    }

    private fun startUpdater() {
        stopUpdater()
        updater = object : Runnable {
            override fun run() {
                mediaPlayer?.let {
                    if (it.isPlaying) {
                        sbPlayer.progress = it.currentPosition
                        tvCurrentTime.text = formatTime(it.currentPosition)
                        handler.postDelayed(this, 500)
                    }
                }
            }
        }
        handler.post(updater!!)
    }

    private fun stopUpdater() {
        updater?.let { handler.removeCallbacks(it) }
        updater = null
    }

    private fun formatTime(ms: Int): String {
        val totalSeconds = ms / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return "%02d:%02d".format(minutes, seconds)
    }

    override fun onDestroy() {
        super.onDestroy()
        pollingRunnable?.let { handler.removeCallbacks(it) }
        stopPlayback()
    }

    // ── Delete recording ────────────────────────────────────────────────────
    private fun confirmAndDelete(item: RecordingItem) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Delete Recording")
            .setMessage("Permanently delete \"${item.filename}\"?")
            .setPositiveButton("Delete") { _, _ -> deleteRecording(item) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun deleteRecording(item: RecordingItem) {
        Thread {
            try {
                val req = Request.Builder()
                    .url("${ServerConfig.tokenUrl(applicationContext)}/recording/${item.filename}")
                    .delete()
                    .build()
                val resp = httpClient.newCall(req).execute()
                val ok   = resp.isSuccessful
                resp.close()
                runOnUiThread {
                    if (ok) {
                        Toast.makeText(this, "Deleted ${item.filename}", Toast.LENGTH_SHORT).show()
                        loadRecordings()
                    } else {
                        Toast.makeText(this, "Server error deleting file", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Delete error: ${e.message}", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    // ── AI Analysis ────────────────────────────────────────────────────────
    private fun runAiAnalysis(file: File) {
        btnAnalyseAI.isEnabled = false
        btnAnalyseAI.text = "Analysing..."
        cardAiResultDr.visibility = View.GONE

        Thread {
            try {
                val b64 = android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
                val body = org.json.JSONObject().apply { put("data", b64) }.toString()
                val resp = aiHttpClient.newCall(
                    Request.Builder()
                        .url("${ServerConfig.aiUrl(applicationContext)}/analyze")
                        .post(body.toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute()
                val json = JSONObject(resp.body!!.string())
                resp.close()
                runOnUiThread { showAiResult(json) }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "AI server unreachable: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                runOnUiThread {
                    btnAnalyseAI.isEnabled = true
                    btnAnalyseAI.text = "🔬 Run AI Diagnosis"
                }
            }
        }.start()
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

        tvAiPredictionDr.text = emoji
        tvAiPredictionDr.setTextColor(color)
        tvAiConfidenceDr.text = "Confidence: ${"%.1f".format(confidence)}%"
        pbNormalDr.progress   = (probNormal   * 100).toInt()
        pbAbnormalDr.progress = (probAbnormal * 100).toInt()
        tvAiMetaDr.text = "${"%.1f".format(durationS)}s recording · $numWindows window(s) analysed"
        cardAiResultDr.visibility = View.VISIBLE
    }

    // ── Data class ─────────────────────────────────────────────────────────
    data class RecordingItem(
        val filename: String,
        val patientId: String,
        val sizeKb: Long,
        val modifiedAt: String
    )

    // ── RecyclerView Adapter (mutable, diff-aware) ─────────────────────────
    inner class RecordingAdapter(
        private val onPlay:   (RecordingItem) -> Unit,
        private val onDelete: (RecordingItem) -> Unit
    ) : RecyclerView.Adapter<RecordingAdapter.VH>() {

        private val items = mutableListOf<RecordingItem>()
        private val newItems = mutableSetOf<String>()   // filenames to highlight

        fun updateData(newList: List<RecordingItem>) {
            val incoming = newList.map { it.filename }.toSet()
            // Mark anything not previously displayed as new
            incoming.forEach { fname ->
                if (items.none { it.filename == fname }) newItems.add(fname)
            }
            items.clear()
            items.addAll(newList)
            notifyDataSetChanged()
        }

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvName:    TextView = view.findViewById(R.id.tvRecFileName)
            val tvMeta:    TextView = view.findViewById(R.id.tvRecMeta)
            val btnPlay:   Button   = view.findViewById(R.id.btnPlayRec)
            val btnDelete: Button   = view.findViewById(R.id.btnDeleteRec)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_doctor_recording, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val isNew = item.filename in newItems
            holder.tvName.text = if (isNew) "🆕 ❤ ${item.filename}" else "❤ ${item.filename}"
            holder.tvName.setTextColor(
                if (isNew) ContextCompat.getColor(holder.itemView.context, R.color.accent_primary)
                else ContextCompat.getColor(holder.itemView.context, R.color.text_primary)
            )
            holder.tvMeta.text = "Patient: ${item.patientId}  ·  ${item.sizeKb} KB"
            holder.btnPlay.setOnClickListener {
                newItems.remove(item.filename)
                notifyItemChanged(position)
                onPlay(item)
            }
            holder.btnDelete.setOnClickListener {
                onDelete(item)
            }
        }

        override fun getItemCount() = items.size
    }
}

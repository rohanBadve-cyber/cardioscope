package com.micfilter.app

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

class HomeActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        
        findViewById<LinearLayout>(R.id.btnListen).setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
        }
        
        findViewById<LinearLayout>(R.id.btnRecordings).setOnClickListener {
            startActivity(Intent(this, RecordingsActivity::class.java))
        }

        findViewById<LinearLayout>(R.id.btnCallDoctor).setOnClickListener {
            startActivity(Intent(this, CallDoctorActivity::class.java))
        }
    }
}

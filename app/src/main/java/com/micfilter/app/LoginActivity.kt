package com.micfilter.app

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class LoginActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)
        
        val rbDoctor   = findViewById<RadioButton>(R.id.rbDoctor)
        val etUsername = findViewById<EditText>(R.id.etUsername)
        val etPassword = findViewById<EditText>(R.id.etPassword)
        val btnLogin   = findViewById<Button>(R.id.btnLogin)


        btnLogin.setOnClickListener {
            val user = etUsername.text.toString().trim()
            val pass = etPassword.text.toString().trim()
            
            if (rbDoctor.isChecked) {
                if (user == "doctor" && pass == "123") {
                    startActivity(Intent(this, DoctorDashboardActivity::class.java))
                    finish()
                } else {
                    Toast.makeText(this, "Invalid doctor credentials. Use doctor / 123", Toast.LENGTH_SHORT).show()
                }
            } else {
                if (user == "patient" && pass == "123") {
                    startActivity(Intent(this, HomeActivity::class.java))
                    finish()
                } else {
                    Toast.makeText(this, "Invalid credentials. Use patient / 123", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

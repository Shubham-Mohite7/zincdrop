package com.example.zincdrop

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.zincdrop.ui.ZincDropApp
import com.example.zincdrop.ui.theme.ZincDropTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ZincDropTheme {
                ZincDropApp()
            }
        }
    }
}

package dev.drishti.remote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.drishti.remote.ui.DrishtiRoot
import dev.drishti.remote.ui.theme.DrishtiTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            DrishtiTheme {
                DrishtiRoot()
            }
        }
    }
}

package app.blinkengraphs

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.blinkengraphs.ui.AppScreen

class MainActivity : ComponentActivity() {
    private val model get() = (application as App).model

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppScreen(model) }
    }

    /** It measures only while it can be seen. */
    override fun onStart() { super.onStart(); model.start() }
    override fun onStop() { super.onStop(); model.stop() }
}

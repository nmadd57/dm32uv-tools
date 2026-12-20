package dm32.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Crash.install(application) { model.traceTail() }
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF1F5FA8), secondary = Color(0xFF3C6E47))) {
                App(model)
            }
        }
    }
}

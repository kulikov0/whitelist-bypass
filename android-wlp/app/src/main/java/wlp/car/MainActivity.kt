package wlp.car

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = TextView(this).apply {
            text = getString(R.string.app_name) + "\n" + getString(R.string.mode_offline)
            textSize = 28f
            setPadding(48, 96, 48, 48)
        }
        setContentView(text)
    }
}

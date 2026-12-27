package app.darkslide

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.darkslide.feel.Feel
import app.darkslide.roll.Roll
import app.darkslide.shell.Keys
import app.darkslide.shell.Page
import app.darkslide.shell.Screen
import app.darkslide.shell.Shell

/** The only activity. It handles its configuration changes itself: a rotation is the mockup's 'layout' event. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        Shell.boot(this, savedInstanceState)
        debugStart()
        window.decorView.setOnApplyWindowInsetsListener { v, insets -> Page.measure(this); v.onApplyWindowInsets(insets) }
        Feel.attach(window.decorView)
        setContent { Screen() }
        if (savedInstanceState == null) taken(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        taken(intent)
    }

    /** What the page was started with; not once more when it is opened again from the recent apps. */
    private fun taken(intent: Intent) {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) Roll.receive(intent)
        debugIntent(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Page.measure(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        Shell.snapshot(outState)
    }

    override fun onStop() {
        super.onStop()
        Shell.stop()
    }

    /** Whatever a touch causes is caused within this call: [Feel] knows by it how old the touch is. */
    override fun dispatchTouchEvent(e: MotionEvent) = Feel.during(e.eventTime) { super.dispatchTouchEvent(e) }

    override fun onKeyDown(keyCode: Int, event: KeyEvent) = Keys.down(event) || super.onKeyDown(keyCode, event)
    override fun onKeyUp(keyCode: Int, event: KeyEvent) = Keys.up(event) || super.onKeyUp(keyCode, event)
}

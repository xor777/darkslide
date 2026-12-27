package app.darkslide

import android.content.Intent

/** Only the debug build listens to intent extras. */
@Suppress("UNUSED_PARAMETER")
fun debugIntent(intent: Intent) = Unit

/** And only a debug build can be made to start in another way. */
fun debugStart() = Unit

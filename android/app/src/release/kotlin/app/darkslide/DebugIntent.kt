package app.darkslide

import android.content.Intent

/** False in the build people use: «Ещё» keeps the rows for whoever builds the app out of it. */
const val DEV_BUILD = false

/** Only the debug build listens to intent extras. */
@Suppress("UNUSED_PARAMETER")
fun debugIntent(intent: Intent) = Unit

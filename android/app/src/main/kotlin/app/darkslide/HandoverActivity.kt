package app.darkslide

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log

/**
 * «Share», «edit in» and «open with» of another app. It hands the addresses to [MainActivity] and is gone: the engine draws
 * into one page, and this way there is one, without a launch mode that would throw the system's picker away when the person
 * comes back by the app's icon.
 */
class HandoverActivity : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            Intent.ACTION_EDIT, Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            else -> emptyList()
        }
        if (uris.isNotEmpty()) try { startActivity(onwards(uris)) } catch (e: SecurityException) {
            // the other app gave no right to read: the page opens all the same and says so
            Log.w("darkslide", "a photo came without the right to read it: ${e.message}")
            startActivity(onwards(uris).apply { clipData = null; removeFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) })
        }
        finish()
    }

    // The launcher's own intent: were it another one, the icon would later open a second page over a task that began here.
    // CLEAR_TOP: a picker that stands over the page makes way.
    private fun onwards(uris: List<Uri>) = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .setClass(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .putParcelableArrayListExtra(URIS, ArrayList(uris))
        .also { out -> out.clipData = ClipData.newRawUri(null, uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } } }

    companion object { const val URIS = "app.darkslide.uris" }
}

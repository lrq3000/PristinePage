package app.pristinepage.testing

import android.app.Activity
import android.content.Intent
import androidx.activity.ComponentActivity

/** Hosts the synthetic picker without loading the ordinary library or running its recovery. */
class LibraryInterruptionPickerActivity : ComponentActivity() {
    internal var admitTreeResult: ((Intent?) -> Boolean)? = null

    @Deprecated("The test host gates the framework result before ActivityResultRegistry can dispatch it.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val gate = admitTreeResult
        if (gate != null && resultCode == Activity.RESULT_OK && !gate(data)) {
            super.onActivityResult(requestCode, Activity.RESULT_CANCELED, null)
        } else {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }
}

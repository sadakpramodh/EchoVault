package com.echovault.app.transcription

import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ModelPickerActivityResultTest {
    @Test
    fun folderAndFilePickersCanLaunchFromFragmentActivity() {
        val activity = Robolectric.buildActivity(PickerHostActivity::class.java).setup().get()

        try {
            activity.folderPicker.launch(null)
        } catch (_: ActivityNotFoundException) {
            // Robolectric may not provide Android's document picker.
        }

        try {
            activity.filesPicker.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            // Robolectric may not provide Android's document picker.
        }
    }

    class PickerHostActivity : FragmentActivity() {
        lateinit var folderPicker: ActivityResultLauncher<Uri?>
        lateinit var filesPicker: ActivityResultLauncher<Array<String>>

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) {}
            filesPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {}
        }
    }
}

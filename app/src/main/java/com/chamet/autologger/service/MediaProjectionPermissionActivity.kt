package com.chamet.autologger.service

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.chamet.autologger.R

class MediaProjectionPermissionActivity : ComponentActivity() {

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val triggerCapture = intent.getBooleanExtra(EXTRA_TRIGGER_CAPTURE, false)
            OverlayCaptureService.startWithProjection(
                context = this,
                resultCode = result.resultCode,
                data = data,
                triggerImmediateCapture = triggerCapture
            )
        } else {
            Toast.makeText(this, R.string.projection_permission_denied, Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    companion object {
        private const val EXTRA_TRIGGER_CAPTURE = "extra_trigger_capture"

        fun createIntent(context: Context, triggerImmediateCapture: Boolean): Intent {
            return Intent(context, MediaProjectionPermissionActivity::class.java).apply {
                putExtra(EXTRA_TRIGGER_CAPTURE, triggerImmediateCapture)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}

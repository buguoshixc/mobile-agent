package com.mobileagent.app.voice

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

class VoicePermissionActivity : ComponentActivity() {
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        VoicePermissionBridge.emitResult(granted)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (VoicePermissionBridge.hasRecordAudioPermission(this)) {
            VoicePermissionBridge.emitResult(true)
            finish()
            return
        }
        if (savedInstanceState == null) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

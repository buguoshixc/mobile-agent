package com.mobileagent.app.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

object VoicePermissionBridge {
    private val _results = MutableSharedFlow<Boolean>(extraBufferCapacity = 4)
    val results: SharedFlow<Boolean> = _results.asSharedFlow()

    fun emitResult(granted: Boolean) {
        _results.tryEmit(granted)
    }

    fun hasRecordAudioPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

    fun launchPermissionRequest(context: Context) {
        val intent = Intent(context, VoicePermissionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        context.startActivity(intent)
    }
}

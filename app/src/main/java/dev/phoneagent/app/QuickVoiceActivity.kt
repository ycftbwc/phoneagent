package dev.phoneagent.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity

object VoiceLaunchExtras {
    const val EXTRA_AUTO_START_VOICE = "dev.phoneagent.app.EXTRA_AUTO_START_VOICE"
    const val EXTRA_ASK_SCREEN = "dev.phoneagent.app.EXTRA_ASK_SCREEN"
    const val EXTRA_LAUNCH_SOURCE = "dev.phoneagent.app.EXTRA_LAUNCH_SOURCE"
}

/**
 * 1-tap Voice Live launcher & toggle activity (noHistory=true).
 * If Voice Live is already active, stops the session immediately in 1 tap and finishes.
 * Otherwise opens MainActivity on the Voice tab with EXTRA_AUTO_START_VOICE.
 */
class QuickVoiceActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as PhoneAgentApplication).container
        val voiceController = container.voiceController
        val settings = container.currentSettings.value

        if (voiceController.isLiveActive()) {
            voiceController.stopSession()
            finish()
            return
        }

        val source = intent?.getStringExtra(VoiceLaunchExtras.EXTRA_LAUNCH_SOURCE) ?: "shortcut"
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            putExtra(OverlayActivity.EXTRA_START_VOICE, true)
            putExtra(VoiceLaunchExtras.EXTRA_AUTO_START_VOICE, settings.autoStartVoiceOnShortcut)
            putExtra(VoiceLaunchExtras.EXTRA_LAUNCH_SOURCE, source)
        }
        startActivity(launchIntent)
        finish()
    }

    companion object {
        const val ACTION_TOGGLE_VOICE = "dev.phoneagent.app.ACTION_QUICK_TOGGLE_VOICE"
        const val ACTION_START_VOICE = "dev.phoneagent.app.ACTION_QUICK_START_VOICE"
    }
}

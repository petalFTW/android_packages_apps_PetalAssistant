package org.petalos.assistant

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

/** Role entry point stays lightweight; models load only after an explicit interaction. */
class AssistantVoiceService : VoiceInteractionService() {
    companion object { var active: AssistantVoiceService? = null; private set }
    override fun onReady() { super.onReady(); active = this }
    override fun onShutdown() { active = null; super.onShutdown() }
    override fun onDestroy() { if (active === this) active = null; super.onDestroy() }
}
class AssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistantOverlaySession(this)
}

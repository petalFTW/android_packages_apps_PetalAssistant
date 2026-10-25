package org.petalos.assistant

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.*

/** System assistant window: no activity launch or draw-over-apps permission required. */
class AssistantOverlaySession(private val host: Context) : VoiceInteractionSession(host) {
    private var model: AssistantModel? = null
    private var store: ViewModelStore? = null
    private var scope: CoroutineScope? = null
    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private lateinit var response: TextView
    private lateinit var responseScroll: ScrollView
    private lateinit var mic: Button
    private lateinit var stop: Button
    private lateinit var progress: ProgressBar
    private lateinit var review: LinearLayout
    private lateinit var reviewTitle: TextView
    private var startingMic = false
    private fun dp(value: Int) = (value * host.resources.displayMetrics.density).toInt()

    init { setTheme(R.style.PetalOverlayTheme) }

    override fun onCreateContentView(): View {
        val context = ContextThemeWrapper(host, R.style.PetalOverlayTheme)
        val root = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(-1, -1)
            setOnClickListener { hide() }
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(24))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(43, 31, 64), Color.rgb(24, 20, 35))).apply {
                cornerRadius = dp(28).toFloat(); setStroke(dp(1), Color.rgb(109, 85, 144))
            }
            elevation = dp(12).toFloat()
            setOnClickListener { /* keep panel touches inside the assistant */ }
        }
        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dp(12), dp(12), dp(12), dp(28))
        })
        fun label(size: Float, text: String = "") = TextView(context).apply {
            textSize = size; setTextColor(Color.rgb(244, 237, 255)); this.text = text
            setPadding(0, dp(2), 0, dp(2))
        }
        fun button(text: String, click: () -> Unit) = Button(context).apply {
            this.text = text; isAllCaps = false; setOnClickListener { click() }
            minHeight = dp(46); textSize = 15f
            setTextColor(Color.rgb(244, 237, 255))
            background = GradientDrawable().apply {
                setColor(Color.rgb(65, 47, 89)); cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.rgb(143, 110, 180))
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            stateListAnimator = null
        }
        fun row(marginTop: Int, block: LinearLayout.() -> Unit) = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            block(); panel.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(marginTop) })
        }
        fun item(child: View, marginTop: Int) = panel.addView(child, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(marginTop) })

        row(0) {
            addView(label(22f, "Syn").apply { setTypeface(null, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("Open Petal") { openApp() }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            addView(button("Close") { hide() }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }
        status = label(14f, "Starting…"); status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        item(status, 12)
        progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        item(progress, 8)
        transcript = label(16f).apply { maxLines = 4 }; item(transcript, 10)
        response = label(18f).apply { setTextIsSelectable(true) }
        responseScroll = ScrollView(context).apply { addView(response); isScrollbarFadingEnabled = true }
        panel.addView(responseScroll, LinearLayout.LayoutParams(-1, dp(150)).apply { topMargin = dp(10) })
        review = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        reviewTitle = label(16f); review.addView(reviewTitle, LinearLayout.LayoutParams(-1, -2))
        val choices = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        choices.addView(button("Cancel action") { model?.reviewed(false) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(5) })
        choices.addView(button("Continue") {
            val action = model?.state?.value?.review ?: return@button
            val launch = action.action as? ReviewAction.Launch
            if (launch == null) { model?.confirmReview(); return@button }
            var failure: String? = null
            val opened = runCatching {
                check(!host.getSystemService(KeyguardManager::class.java).isDeviceLocked) { "Unlock your phone to open that." }
                host.startActivity(launch.intent); true
            }.getOrElse { failure = it.message ?: "That app could not be opened."; false }
            model?.reviewed(opened, failure)
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(5) })
        review.addView(choices, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        item(review, 10)
        val controls = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        mic = button("Talk") {
            model?.let { if (it.state.value.listening) it.finishListening(true) else beginListening() }
        }
        stop = button("Stop") { startingMic = false; model?.stop() }
        controls.addView(mic, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(5) })
        controls.addView(stop, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(5) })
        panel.addView(controls, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        item(label(12f, "On-device voice · tap outside to dismiss"), 12)
        return root
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        if (!host.getSharedPreferences("assistant", Context.MODE_PRIVATE).getBoolean("assistant_overlay", true)) {
            setUiEnabled(false); openApp(); finish(); return
        }
        setUiEnabled(true)
        // Repeated button presses interrupt the current turn instead of stacking sessions.
        pauseModel()
        val next = model ?: run {
            val application = host.applicationContext as Application
            val nextStore = ViewModelStore()
            val created = ViewModelProvider(nextStore, ViewModelProvider.AndroidViewModelFactory.getInstance(application))[AssistantModel::class.java]
            // Headless overlay: no conversation tracking; every request is a fresh task.
            created.setStateless(true)
            model = created; store = nextStore; created
        }
        next.refreshSettings()
        next.refreshPermissions()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        startingMic = true
        scope!!.launch { next.state.collect { state ->
            render(state)
            if (startingMic && state.voicePacks) { startingMic = false; beginListening() }
        } }
    }

    private fun render(state: AssistantState) {
        if (!::status.isInitialized) return
        val hasMic = host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val locked = host.getSystemService(KeyguardManager::class.java).isDeviceLocked
        status.text = when {
            locked -> "Unlock your phone to talk to Syn."
            !hasMic -> "Open Petal to allow microphone access."
            state.error != null -> state.error
            !state.voicePacks -> "Open Petal to set up the voice models."
            state.listening -> "Listening · send after a pause, or tap Send now"
            state.busy -> state.status
            else -> "Ready when you are"
        }
        transcript.text = if (state.partial.isNotBlank()) state.partial else state.messages.lastOrNull { it.role == "user" }?.text.orEmpty()
        transcript.visibility = if (transcript.text.isBlank()) View.GONE else View.VISIBLE
        val lastReply = state.messages.lastOrNull { it.role == "assistant" && !it.isToolCall() }?.text.orEmpty()
        response.text = if (state.speaking && state.spokenChars in 1 until lastReply.length) Answers.revealUpTo(lastReply, state.spokenChars) else lastReply
        responseScroll.visibility = if (response.text.isBlank()) View.GONE else View.VISIBLE
        // Follow the voice smoothly, but never fight a user who scrolled up to read.
        if (state.speaking && !responseScroll.canScrollVertically(1)) {
            responseScroll.post { responseScroll.smoothScrollTo(0, response.height) }
        }
        progress.visibility = if (state.listening || state.busy) View.VISIBLE else View.INVISIBLE
        mic.text = if (state.listening) "Send now" else if (state.busy) "Interrupt & talk" else "Talk"
        mic.isEnabled = hasMic && !locked && state.voicePacks && state.setup == null && state.status != "Finishing transcription…"
        stop.isEnabled = state.listening || state.busy || state.status == "Finishing transcription…"
        review.visibility = if (state.review == null) View.GONE else View.VISIBLE
        reviewTitle.text = state.review?.let { "Review action: ${it.title}" }.orEmpty()
    }

    private fun beginListening() {
        if (host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            host.getSystemService(KeyguardManager::class.java).isDeviceLocked) return
        model?.listen(autoSend = true)
    }
    private fun openApp() {
        startingMic = false; model?.stop()
        startAssistantActivity(Intent(host, AssistantActivity::class.java))
        hide()
    }
    private fun pauseModel() {
        startingMic = false; scope?.cancel(); scope = null
        model?.stop()
    }
    override fun onHide() { pauseModel(); super.onHide() }
    override fun onDestroy() { pauseModel(); store?.clear(); store = null; model = null; super.onDestroy() }
    override fun onBackPressed() { hide() }
}

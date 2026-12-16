package com.zenvora.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import org.json.JSONObject
import java.util.Locale

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    companion object {
        const val SITE = "https://zenvora-6r32.onrender.com"
        const val REQ_MIC = 11
    }

    private lateinit var web: WebView
    private var tts: TextToSpeech? = null
    private var recognizer: SpeechRecognizer? = null
    private var lang = "bn-BD"

    private val aliases = mapOf(
        "ফেসবুক" to "facebook", "হোয়াটসঅ্যাপ" to "whatsapp", "হোয়াটসাপ" to "whatsapp",
        "ইউটিউব" to "youtube", "ক্যামেরা" to "camera", "সেটিংস" to "settings",
        "ম্যাসেঞ্জার" to "messenger", "মেসেঞ্জার" to "messenger", "টেলিগ্রাম" to "telegram",
        "গ্যালারি" to "gallery", "ক্রোম" to "chrome", "ইনস্টাগ্রাম" to "instagram",
        "ফোন" to "phone", "ক্যালকুলেটর" to "calculator", "ঘড়ি" to "clock"
    )

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)

        val root = FrameLayout(this)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) {
                    runOnUiThread { request.grant(request.resources) }
                }
            }
            addJavascriptInterface(Bridge(), "ZenvoraAndroid")
        }
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val mic = Button(this).apply {
            text = "🎤"
            textSize = 20f
            setOnClickListener { startListening() }
            setOnLongClickListener {
                lang = if (lang == "bn-BD") "en-US" else "bn-BD"
                Toast.makeText(this@MainActivity, "Voice language: $lang", Toast.LENGTH_SHORT).show()
                true
            }
        }
        mic.alpha = 0.75f
        root.addView(mic, FrameLayout.LayoutParams(130, 130).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(0, 500, 10, 0)
        })
        makeDraggable(mic)

        val setup = Button(this).apply {
            text = "⚙"
            setOnClickListener { showSetup() }
        }
        setup.alpha = 0.75f
        root.addView(setup, FrameLayout.LayoutParams(100, 100).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(0, 680, 20, 0)
        })
        makeDraggable(setup)

        setContentView(root)
        web.loadUrl(SITE)

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(v: View) {
        var dX = 0f
        var dY = 0f
        var startX = 0f
        var startY = 0f
        var downTime = 0L
        v.setOnTouchListener { view, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    dX = view.x - e.rawX
                    dY = view.y - e.rawY
                    startX = e.rawX
                    startY = e.rawY
                    downTime = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    view.x = e.rawX + dX
                    view.y = e.rawY + dY
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = Math.abs(e.rawX - startX) > 15 || Math.abs(e.rawY - startY) > 15
                    if (!moved) {
                        if (System.currentTimeMillis() - downTime > 600) view.performLongClick()
                        else view.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        recognizer?.destroy()
        tts?.shutdown()
        super.onDestroy()
    }

    // ---------- TTS ----------
    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) tts?.language = Locale.US
    }

    private fun speak(text: String) {
        val hasBangla = text.any { it in '\u0980'..'\u09FF' }
        val t = tts ?: return
        val locale = if (hasBangla) Locale("bn", "BD") else Locale.US
        if (t.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) t.setLanguage(Locale.US)
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "zenvora")
    }

    // ---------- Voice input ----------
    private fun startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Speech recognition nai (Google app lagbe)", Toast.LENGTH_LONG).show()
            return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    Toast.makeText(this@MainActivity, "Bolo...", Toast.LENGTH_SHORT).show()
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    Toast.makeText(this@MainActivity, "Shunte parlam na (code $error)", Toast.LENGTH_SHORT).show()
                }
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!text.isNullOrBlank()) handleCommand(text)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
        }
        recognizer?.startListening(intent)
    }

    // ---------- Command router ----------
    private val openPatterns = listOf(
        Regex("^(?:open|launch|start|ওপেন|খোলো|খুলো)\\s+(.+)$"),
        Regex("^(.+?)\\s+(?:open koro|open kor|open|kholo|khulo|chalu koro|ওপেন করো|ওপেন কর|খোলো|খুলো|খোল)$")
    )
    private val readWords = listOf("message", "notification", "মেসেজ", "নোটিফিকেশন")
    private val readVerbs = listOf("read", "porho", "poro", "pora", "shuno", "bolo", "পড়", "শোনাও", "বলো")

    private fun handleCommand(raw: String) {
        val t = raw.lowercase(Locale.ROOT).trim()
        Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

        // 1. messages
        if (readWords.any { t.contains(it) } && readVerbs.any { t.contains(it) }) {
            readMessages(); return
        }
        // 2. phone control (needs Accessibility)
        val phoneCmd = when {
            t in setOf("home", "go home", "হোম") -> "home"
            t in setOf("back", "go back", "ব্যাক", "পিছনে যাও") -> "back"
            t in setOf("recents", "recent apps", "রিসেন্ট") -> "recents"
            t.startsWith("scroll down") || t.contains("নিচে") -> "down"
            t.startsWith("scroll up") || t.contains("উপরে") -> "up"
            else -> null
        }
        if (phoneCmd != null) { runPhoneCommand(phoneCmd); return }
        val clickMatch = Regex("^(?:click|tap|press|ক্লিক)\\s+(.+)$").find(t)
        if (clickMatch != null) {
            val svc = ZenvoraAccessibilityService.instance
            if (svc == null) { needAccessibility(); return }
            val ok = svc.clickText(clickMatch.groupValues[1])
            speak(if (ok) "Done" else "Button khuje pai nai")
            return
        }
        // 3. open app
        for (p in openPatterns) {
            val m = p.find(t) ?: continue
            val name = m.groupValues[1].replace(Regex("^(?:app|অ্যাপ)\\s+"), "").trim()
            val label = openApp(name)
            speak(if (label != null) "$label open hocche" else "$name app pai nai")
            return
        }
        // 4. anything else -> ZENVORA web chat
        web.evaluateJavascript("window.zenvoraVoice && window.zenvoraVoice(${JSONObject.quote(raw)})", null)
    }

    private fun runPhoneCommand(cmd: String) {
        val svc = ZenvoraAccessibilityService.instance
        if (svc == null) { needAccessibility(); return }
        when (cmd) {
            "home" -> svc.home()
            "back" -> svc.back()
            "recents" -> svc.recents()
            "down" -> svc.scroll(true)
            "up" -> svc.scroll(false)
        }
    }

    private fun needAccessibility() {
        speak("Accessibility on koro")
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun openApp(nameRaw: String): String? {
        val name = (aliases[nameRaw] ?: nameRaw).lowercase(Locale.ROOT)
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
        val match = apps.firstOrNull { it.loadLabel(pm).toString().lowercase(Locale.ROOT) == name }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase(Locale.ROOT).contains(name) }
            ?: return null
        val intent = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return null
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        return match.loadLabel(pm).toString()
    }

    private fun readMessages() {
        if (!ZenvoraNotificationService.isEnabled(this)) {
            speak("Notification access on koro")
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            return
        }
        val list = NotifStore.latest(5)
        if (list.isEmpty()) { speak("Kono notun message nai"); return }
        speak(list.joinToString(". ") { "${it.app} theke ${it.title}: ${it.text}" })
    }

    private fun showSetup() {
        val items = arrayOf("Notification access (message porhar jonno)", "Accessibility (app control er jonno)", "Voice language bodlao (bn/en)")
        AlertDialog.Builder(this).setTitle("ZENVORA setup").setItems(items) { _, i ->
            when (i) {
                0 -> startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                1 -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                2 -> {
                    lang = if (lang == "bn-BD") "en-US" else "bn-BD"
                    Toast.makeText(this, "Voice language: $lang", Toast.LENGTH_SHORT).show()
                }
            }
        }.show()
    }

    // ---------- JS bridge: web page can call these ----------
    inner class Bridge {
        @JavascriptInterface fun isAndroid(): Boolean = true
        @JavascriptInterface fun speak(text: String) { runOnUiThread { this@MainActivity.speak(text) } }
        @JavascriptInterface fun openApp(name: String): Boolean {
            var ok = false
            val latch = java.util.concurrent.CountDownLatch(1)
            runOnUiThread { ok = this@MainActivity.openApp(name) != null; latch.countDown() }
            latch.await()
            return ok
        }
        @JavascriptInterface fun readMessages() { runOnUiThread { this@MainActivity.readMessages() } }
        @JavascriptInterface fun runCommand(text: String) { runOnUiThread { handleCommand(text) } }
    }
}

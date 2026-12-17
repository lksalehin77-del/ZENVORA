package com.zenvora.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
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

class MainActivity : Activity() {

    companion object {
        const val SITE = "https://zenvora-6r32.onrender.com"
        const val REQ_ALL = 11

        @Volatile
        var instance: MainActivity? = null
    }

    private lateinit var web: WebView
    private var recognizer: SpeechRecognizer? = null
    private var pageLoaded = false
    private var pendingChat: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this
        Brain.init(applicationContext)
        Brain.webSender = { sendToWeb(it) }

        val root = FrameLayout(this)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    pageLoaded = true
                    val t = pendingChat
                    if (t != null) {
                        pendingChat = null
                        web.postDelayed({ sendToWeb(t) }, 1200)
                    }
                }
            }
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
                val l = Brain.toggleLang()
                Toast.makeText(this@MainActivity, "Voice language: $l", Toast.LENGTH_SHORT).show()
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
        handleIntent(intent)
        askPermissions()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        val t = i?.getStringExtra("chat_text") ?: return
        i.removeExtra("chat_text")
        if (pageLoaded) sendToWeb(t) else pendingChat = t
    }

    private fun askPermissions() {
        val want = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 33) want.add(Manifest.permission.POST_NOTIFICATIONS)
        val need = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), REQ_ALL)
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
        Brain.webSender = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ---------- send text into the ZENVORA web chat ----------
    fun sendToWeb(text: String) {
        val q = JSONObject.quote(text)
        val js = """
        (function(t){
          if (window.zenvoraVoice) { window.zenvoraVoice(t); return; }
          var el = document.querySelector('textarea, input[type=text], input:not([type])');
          if (!el) return;
          var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
          Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, t);
          el.dispatchEvent(new Event('input', {bubbles: true}));
          setTimeout(function(){
            var b = document.querySelector('button[type=submit], #send, #sendBtn, .send, [aria-label*="end" i], [title*="end" i]');
            if (b) { b.click(); } else {
              el.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true}));
            }
          }, 150);
        })($q);
        """.trimIndent()
        runOnUiThread { web.evaluateJavascript(js, null) }
    }

    // ---------- one-shot mic button ----------
    private fun startListening() {
        if (VoiceService.instance != null) {
            Toast.makeText(this, "Live mode on ache, 'Zenvora' bole dako", Toast.LENGTH_SHORT).show()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPermissions()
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
                    if (!text.isNullOrBlank()) Brain.handle(text)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Brain.lang())
        }
        recognizer?.startListening(intent)
    }

    private fun toggleLive() {
        if (VoiceService.instance != null) {
            stopService(Intent(this, VoiceService::class.java))
            Toast.makeText(this, "Live mode bondho", Toast.LENGTH_SHORT).show()
        } else {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                askPermissions()
                return
            }
            startForegroundService(Intent(this, VoiceService::class.java))
            Toast.makeText(this, "Live mode chalu. 'Zenvora' bole dako", Toast.LENGTH_LONG).show()
        }
    }

    private fun showSetup() {
        val live = VoiceService.instance != null
        val silent = Brain.isSilent()
        val items = arrayOf(
            if (live) "Live mode BONDHO koro" else "Live mode CHALU koro",
            if (silent) "Silent mode OFF koro" else "Silent mode ON koro",
            "Notification access",
            "Accessibility",
            "Brightness permission",
            "Voice language bodlao (ekhon: ${Brain.lang()})",
            "App settings (Autostart / Battery)"
        )
        AlertDialog.Builder(this).setTitle("ZENVORA setup").setItems(items) { _, i ->
            when (i) {
                0 -> toggleLive()
                1 -> Brain.setSilent(!silent)
                2 -> startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                3 -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                4 -> startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
                5 -> Toast.makeText(this, "Voice language: ${Brain.toggleLang()}", Toast.LENGTH_SHORT).show()
                6 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }.show()
    }

    // ---------- JS bridge: web page can call these ----------
    inner class Bridge {
        @JavascriptInterface fun isAndroid(): Boolean = true
        @JavascriptInterface fun speak(text: String) { runOnUiThread { Brain.speak(text, true) } }
        @JavascriptInterface fun runCommand(text: String) { runOnUiThread { Brain.handle(text) } }
    }
}

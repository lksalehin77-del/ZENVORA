package com.zenvora.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.SearchManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.AlarmClock
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.view.KeyEvent
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale

// =====================================================================
//  Brain: sob command ekhane handle hoy
// =====================================================================
object Brain {
    private lateinit var app: Context
    private var inited = false
    private val main = Handler(Looper.getMainLooper())

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var queued = 0
    private var lastSpeakAt = 0L
    private val early = ArrayList<String>()

    @Volatile var speaking = false
    @Volatile var awakeUntil = 0L
    @Volatile var inConversation = false
    @Volatile var ringing = false
    var webSender: ((String) -> Unit)? = null

    private var ringNumber: String? = null
    private var ringScheduled = false
    private var pendingAction: (() -> Unit)? = null
    private var pendingUntil = 0L
    private var ringtone: Ringtone? = null
    private val lastSpoken = HashMap<String, Long>()

    private val yesWords = setOf("ha", "haan", "han", "hya", "yes", "ok", "okay", "thik", "pathao", "send", "হ্যাঁ", "হ্যা", "হাঁ", "ঠিক", "পাঠাও")
    private val noWords = setOf("na", "no", "nah", "cancel", "thak", "না", "থাক")

    private val aliases = mapOf(
        "ফেসবুক" to "facebook", "হোয়াটসঅ্যাপ" to "whatsapp", "হোয়াটসাপ" to "whatsapp",
        "ইউটিউব" to "youtube", "ক্যামেরা" to "camera", "সেটিংস" to "settings",
        "ম্যাসেঞ্জার" to "messenger", "মেসেঞ্জার" to "messenger", "টেলিগ্রাম" to "telegram",
        "গ্যালারি" to "gallery", "ক্রোম" to "chrome", "ইনস্টাগ্রাম" to "instagram",
        "ফোন" to "phone", "ক্যালকুলেটর" to "calculator", "ঘড়ি" to "clock"
    )

    private val openPatterns = listOf(
        Regex("^(?:open|launch|start|ওপেন|খোলো|খুলো)\\s+(.+)$"),
        Regex("^(.+?)\\s+(?:open koro|open kor|open|kholo|khulo|chalu koro|ওপেন করো|ওপেন কর|খোলো|খুলো|খোল)$")
    )

    private val wakeRegex = Regex("zen\\s?vora|zenora|jen\\s?vora|genvora|zenvara|zenwora|জেন\\s?ভোরা|জেন\\s?ভরা|জেনোভা|জেনভা|ঝেনভোরা")

    // ---------------- init / prefs ----------------
    fun init(ctx: Context) {
        if (inited) return
        inited = true
        app = ctx.applicationContext
        tts = TextToSpeech(app) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { finished() }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { finished() }
                })
                val copy = ArrayList(early)
                early.clear()
                copy.forEach { speakNow(it) }
            }
        }
    }

    private fun prefs() = app.getSharedPreferences("zenvora", Context.MODE_PRIVATE)
    fun isSilent(): Boolean = prefs().getBoolean("silent", false)
    fun setSilent(v: Boolean) { prefs().edit().putBoolean("silent", v).apply() }
    fun lang(): String = prefs().getString("lang", "bn-BD") ?: "bn-BD"
    fun toggleLang(): String {
        val n = if (lang() == "bn-BD") "en-US" else "bn-BD"
        prefs().edit().putString("lang", n).apply()
        return n
    }

    fun wake(ms: Long) { awakeUntil = System.currentTimeMillis() + ms }

    private fun granted(p: String) = app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun has(t: String, vararg w: String) = w.any { t.contains(it) }

    // ---------------- speaking ----------------
    fun speak(text: String, force: Boolean = false) {
        if (!inited) return
        if (!force && isSilent()) return
        if (!ttsReady) { early.add(text); return }
        speakNow(text)
    }

    private fun speakNow(text: String) {
        val t = tts ?: return
        val bn = text.any { it in '\u0980'..'\u09FF' }
        if (t.setLanguage(if (bn) Locale("bn", "BD") else Locale.US) < TextToSpeech.LANG_AVAILABLE) {
            t.setLanguage(Locale.US)
        }
        queued++
        speaking = true
        lastSpeakAt = System.currentTimeMillis()
        VoiceService.instance?.cancelListening()
        val r = t.speak(text, TextToSpeech.QUEUE_ADD, null, "z" + System.nanoTime())
        if (r != TextToSpeech.SUCCESS) finished()
        main.postDelayed({
            if (speaking && System.currentTimeMillis() - lastSpeakAt > 30000) {
                queued = 0
                speaking = false
                VoiceService.instance?.resumeListening()
            }
        }, 31000)
    }

    private fun finished() {
        main.post {
            if (queued > 0) queued--
            if (queued == 0) {
                speaking = false
                if (inConversation) wake(15000)
                VoiceService.instance?.resumeListening()
            }
        }
    }

    fun stopSpeaking() {
        tts?.stop()
        queued = 0
        speaking = false
        VoiceService.instance?.resumeListening()
    }

    // ---------------- wake word ----------------
    fun hasWake(raw: String) = wakeRegex.containsMatchIn(raw.lowercase(Locale.ROOT))

    fun stripWake(raw: String): String {
        val t = raw.lowercase(Locale.ROOT)
        val m = wakeRegex.find(t) ?: return t.trim()
        val before = t.substring(0, m.range.first)
        val after = t.substring(m.range.last + 1)
        return (before + " " + after)
            .trim()
            .replace(Regex("^(?:hey|hi|ok|okay|hello|ওহে|হ্যালো|হে)\\s+"), "")
            .trim(' ', ',', '.', '!', '?')
    }

    private fun norm(raw: String): String {
        val sb = StringBuilder()
        for (c in raw.lowercase(Locale.ROOT)) {
            sb.append(if (c in '\u09E6'..'\u09EF') ('0' + (c - '\u09E6')) else c)
        }
        return sb.toString().trim().trimEnd('.', '?', '!', '।', ',').replace(Regex("\\s+"), " ")
    }

    // ---------------- helpers ----------------
    fun startAct(i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(i)
    }

    private fun tryStart(vararg intents: Intent): Boolean {
        for (i in intents) {
            try { startAct(i); return true } catch (e: Exception) { }
        }
        return false
    }

    private fun confirm(question: String, action: () -> Unit) {
        pendingAction = action
        pendingUntil = System.currentTimeMillis() + 25000
        inConversation = true
        wake(25000)
        speak(question, true)
    }

    private fun acc() = ZenvoraAccessibilityService.instance

    private fun needAccessibility() {
        speak("Accessibility on koro", true)
        startAct(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    // =====================================================================
    //  MAIN ROUTER
    // =====================================================================
    fun handle(raw: String) {
        if (!inited) return
        val t = norm(raw)
        if (t.isBlank()) return
        Toast.makeText(app, t, Toast.LENGTH_SHORT).show()

        // ---- pending yes / no ----
        val p = pendingAction
        if (p != null) {
            pendingAction = null
            if (System.currentTimeMillis() < pendingUntil) {
                val words = t.split(" ")
                if (words.any { it in noWords }) { speak("Thik ache, cancel korlam", true); return }
                if (words.any { it in yesWords }) { p(); return }
            }
        }

        // ---- incoming call answer / reject ----
        if (ringing) {
            if (has(t, "dhoro", "dhor", "receive", "answer", "uthao", "ধরো", "ধর", "উঠাও", "রিসিভ")) { answerCall(); return }
            if (has(t, "kete", "reject", "cut", "kato", "কেটে", "কাটো", "রিজেক্ট")) { endCall(); return }
        }

        // ---- stop / silent ----
        if (t in setOf("stop", "thamo", "thamun", "থামো", "থামুন")) { stopSpeaking(); stopRing(); return }
        if (t.startsWith("silent off") || t.startsWith("silent mode off") || t == "kotha bolo" || t == "uthho" || t == "কথা বলো") {
            setSilent(false); speak("Ji boss, ar kotha bolbo", true); return
        }
        if (has(t, "chup thako", "chup koro", "silent mode", "silent on", "চুপ থাকো", "চুপ করো")) {
            setSilent(true); stopSpeaking(); return
        }

        // ---- find phone ----
        if (t == "kothay" || has(t, "tumi kothay", "phone kothay", "phone khuje", "ফোন কোথায়")) { ringPhone(); return }

        // ---- call ----
        Regex("^(.+?)(?:\\s+ke|\\s*কে)\\s+(?:call|phone|কল|ফোন)\\s+(?:koro|kor|dao|lagao|করো|কর|দাও|লাগাও)$").find(t)?.let {
            callContact(it.groupValues[1]); return
        }
        Regex("^call\\s+(.+)$").find(t)?.let { callContact(it.groupValues[1]); return }

        // ---- sms ----
        Regex("^(.+?)(?:\\s+ke|\\s*কে)\\s+(?:sms|message|msg|মেসেজ|এসএমএস)\\s+(?:pathao|pathaw|pathan|send koro|dao|পাঠাও)\\s+(.+)$").find(t)?.let {
            smsTo(it.groupValues[1], it.groupValues[2]); return
        }

        // ---- reply to last chat message ----
        Regex("^(?:reply|রিপ্লাই|uttor|উত্তর)\\s+(?:koro|dao|pathao|করো|দাও)\\s+(.+)$").find(t)?.let {
            replyLatest(it.groupValues[1]); return
        }

        // ---- read messages ----
        if (has(t, "message", "notification", "মেসেজ", "নোটিফিকেশন") &&
            has(t, "read", "porho", "poro", "pora", "shuno", "bolo", "পড়", "শোনাও", "বলো")) {
            readMessages(); return
        }

        // ---- reminder / timer / alarm ----
        Regex("^(\\d+)\\s*(?:minute|min|মিনিট)\\s*(?:pore|por|later)\\s+(.+?)\\s+(?:mone koriye dao|mone koriye|remind koro|remind me)$").find(t)?.let {
            val n = it.groupValues[1].toInt()
            setTimerSeconds(n * 60, it.groupValues[2])
            speak("$n minute pore mone koriye dibo", true)
            return
        }
        if (has(t, "timer", "টাইমার")) { setTimer(t); return }
        if (has(t, "alarm", "অ্যালার্ম", "এলার্ম")) { setAlarm(t); return }

        // ---- torch / volume / brightness ----
        if (has(t, "torch", "flashlight", "টর্চ")) {
            torch(!has(t, "nibhao", "off", "bondho", "bondo", "নিভাও", "বন্ধ")); return
        }
        if (has(t, "volume", "ভলিউম")) { volume(t); return }
        if (has(t, "brightness", "ব্রাইটনেস")) { brightness(t); return }

        // ---- phone control (accessibility) ----
        when {
            t in setOf("home", "go home", "হোম") -> { acc()?.home() ?: needAccessibility(); return }
            t in setOf("back", "go back", "ব্যাক", "পিছনে যাও") -> { acc()?.back() ?: needAccessibility(); return }
            t in setOf("recents", "recent apps", "রিসেন্ট") -> { acc()?.recents() ?: needAccessibility(); return }
            t.startsWith("scroll down") || t.contains("নিচে") -> { acc()?.scroll(true) ?: needAccessibility(); return }
            t.startsWith("scroll up") || t.contains("উপরে") -> { acc()?.scroll(false) ?: needAccessibility(); return }
            has(t, "screenshot", "স্ক্রিনশট") -> {
                val a = acc(); if (a == null) needAccessibility() else { a.screenshot(); speak("Screenshot nilam") }; return
            }
            t.startsWith("lock") || has(t, "phone lock", "screen lock", "লক করো") -> {
                val a = acc(); if (a == null) needAccessibility() else a.lockScreen(); return
            }
            has(t, "quick settings", "control center") -> { acc()?.quickSettings() ?: needAccessibility(); return }
            has(t, "notification dekhao", "notification panel", "notification nambao") -> { acc()?.notifications() ?: needAccessibility(); return }
            has(t, "screen porho", "screen read", "screen ki ache", "স্ক্রিন পড়ো") -> { readScreen(); return }
        }
        Regex("^(?:type koro|type|likho|লেখো|লিখো)\\s+(.+)$").find(t)?.let {
            val a = acc()
            if (a == null) needAccessibility()
            else speak(if (a.typeText(it.groupValues[1])) "Likhe dilam" else "Likhar jaygay khuje pai nai")
            return
        }
        if (t == "send koro" || t == "send") {
            val a = acc()
            if (a == null) needAccessibility() else a.clickText("Send")
            return
        }
        Regex("^(?:click|tap|press|ক্লিক)\\s+(.+)$").find(t)?.let {
            val a = acc()
            if (a == null) needAccessibility()
            else speak(if (a.clickText(it.groupValues[1])) "Done" else "Button khuje pai nai")
            return
        }

        // ---- youtube / music ----
        if (has(t, "youtube", "ইউটিউব")) {
            val stop = setOf("youtube", "youtube-e", "e", "-e", "search", "koro", "khujo", "dekhao", "chalao", "play", "open", "kholo", "dao", "ইউটিউব", "ইউটিউবে", "সার্চ", "করো")
            val q = t.split(" ").filter { it !in stop }.joinToString(" ").trim()
            if (q.isNotBlank()) { youtubeSearch(q); return }
        }
        if (has(t, "pause", "gaan thamao", "gaan bondho", "গান বন্ধ")) { mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE); return }
        if (has(t, "next gaan", "porer gaan", "next song", "পরের গান")) { mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT); return }
        if (has(t, "previous gaan", "ager gaan", "previous song")) { mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS); return }
        if ((has(t, "gaan", "গান", "song", "music") || t.startsWith("play ")) &&
            has(t, "chalao", "chalu", "play", "bajao", "চালাও", "চালু", "বাজাও")) {
            playMusic(t); return
        }

        // ---- navigate ----
        Regex("^navigate\\s+(?:to\\s+)?(.+)$").find(t)?.let { navigate(it.groupValues[1]); return }
        Regex("^(.+?)\\s+(?:navigate koro|navigate kor|navigate|jabo|directions dao|route dao)$").find(t)?.let {
            navigate(it.groupValues[1].replace(Regex("[-\\s]e$"), "")); return
        }

        // ---- briefing ----
        if (has(t, "briefing", "good morning", "ki khobor", "khobor ki", "ব্রিফিং", "সুপ্রভাত")) { briefing(); return }

        // ---- open app ----
        for (pt in openPatterns) {
            val m = pt.find(t) ?: continue
            val name = m.groupValues[1].replace(Regex("^(?:app|অ্যাপ)\\s+"), "").trim()
            val label = openApp(name)
            speak(if (label != null) "$label open hocche" else "$name app pai nai")
            return
        }

        // ---- everything else -> ZENVORA chat ----
        forwardChat(raw)
    }

    private fun forwardChat(text: String) {
        val w = webSender
        if (w != null) { w(text); return }
        try {
            startAct(Intent(app, MainActivity::class.java).putExtra("chat_text", text))
        } catch (e: Exception) {
            speak("ZENVORA app ta khulo, tarpor bolo", true)
        }
    }

    // =====================================================================
    //  Messages / notifications
    // =====================================================================
    fun announceMsg(pkg: String, label: String, title: String, isMoney: Boolean) {
        val key = "$pkg|$title"
        val now = System.currentTimeMillis()
        if (now - (lastSpoken[key] ?: 0L) < 8000) return
        lastSpoken[key] = now
        inConversation = true
        speak(if (isMoney) "Boss, $title theke message ashche" else "Boss, $label e $title er message ashche")
    }

    private fun readMessages() {
        if (!ZenvoraNotificationService.isEnabled(app)) {
            speak("Notification access on koro", true)
            startAct(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            return
        }
        val list = NotifStore.latest(5)
        if (list.isEmpty()) { speak("Kono notun message nai", true); return }
        speak(list.joinToString(". ") { "${it.app} theke ${it.title}: ${it.text}" }, true)
    }

    private fun replyLatest(body: String) {
        val m = NotifStore.latest(30).firstOrNull { it.action != null }
        if (m == null) { speak("Reply korar moto message nai", true); return }
        confirm("${m.title} ke '$body' reply pathabo? Ha naki na?") {
            speak(if (replyTo(m, body)) "Reply pathiyechi" else "Reply jayni", true)
        }
    }

    private fun replyTo(m: Msg, text: String): Boolean {
        val a = m.action ?: return false
        val ris = a.remoteInputs ?: return false
        val intent = Intent()
        val bundle = Bundle()
        for (ri in ris) bundle.putCharSequence(ri.resultKey, text)
        RemoteInput.addResultsToIntent(ris, intent, bundle)
        return try { a.actionIntent.send(app, 0, intent); true } catch (e: Exception) { false }
    }

    // =====================================================================
    //  Calls
    // =====================================================================
    private fun findContact(name: String): Pair<String, String>? {
        app.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?",
            arrayOf("%$name%"), null
        )?.use { c ->
            if (c.moveToFirst()) return Pair(c.getString(0), c.getString(1))
        }
        return null
    }

    private fun contactName(number: String): String? {
        if (!granted(Manifest.permission.READ_CONTACTS)) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        try {
            app.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) return it.getString(0)
            }
        } catch (e: Exception) { }
        return null
    }

    private fun callContact(name: String) {
        if (!granted(Manifest.permission.READ_CONTACTS)) { speak("Contacts permission dao", true); return }
        val c = findContact(name)
        if (c == null) { speak("$name er number pai nai", true); return }
        speak("${c.first} ke call korchi")
        val action = if (granted(Manifest.permission.CALL_PHONE)) Intent.ACTION_CALL else Intent.ACTION_DIAL
        startAct(Intent(action, Uri.parse("tel:" + Uri.encode(c.second))))
    }

    private fun smsTo(name: String, body: String) {
        if (!granted(Manifest.permission.READ_CONTACTS)) { speak("Contacts permission dao", true); return }
        val c = findContact(name) ?: run { speak("$name er number pai nai", true); return }
        confirm("${c.first} ke '$body' SMS pathabo? Ha naki na?") { sendSms(c.second, body, c.first) }
    }

    @Suppress("DEPRECATION")
    private fun sendSms(number: String, body: String, who: String) {
        if (!granted(Manifest.permission.SEND_SMS)) { speak("SMS permission dao", true); return }
        try {
            val sm = SmsManager.getDefault()
            sm.sendMultipartTextMessage(number, null, sm.divideMessage(body), null, null)
            speak("$who ke SMS pathiyechi", true)
        } catch (e: Exception) {
            speak("SMS jayni", true)
        }
    }

    fun onRinging(number: String?) {
        ringing = true
        if (number != null) ringNumber = number
        if (ringScheduled) return
        ringScheduled = true
        main.postDelayed({
            ringScheduled = false
            if (!ringing) return@postDelayed
            val n = ringNumber
            val name = if (n != null) (contactName(n) ?: n) else "ekta number"
            inConversation = true
            wake(25000)
            speak("Boss, $name call korche. Dhorbo naki kete debo?", true)
        }, 900)
    }

    fun onCallEnded() {
        ringing = false
        ringNumber = null
    }

    @SuppressLint("MissingPermission")
    private fun answerCall() {
        if (!granted(Manifest.permission.ANSWER_PHONE_CALLS)) { speak("Call dhorar permission dao", true); return }
        try {
            (app.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).acceptRingingCall()
            ringing = false
        } catch (e: Exception) {
            speak("Call dhora gelo na", true)
        }
    }

    @SuppressLint("MissingPermission")
    private fun endCall() {
        if (!granted(Manifest.permission.ANSWER_PHONE_CALLS)) { speak("Call katar permission dao", true); return }
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                (app.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).endCall()
            }
            ringing = false
        } catch (e: Exception) {
            speak("Call kata gelo na", true)
        }
    }

    // =====================================================================
    //  Alarm / timer
    // =====================================================================
    private fun parseTime(t: String): Pair<Int, Int>? {
        val m = Regex("(\\d{1,2})(?:[:.](\\d{2}))?").find(t) ?: return null
        var h = m.groupValues[1].toInt()
        val min = if (m.groupValues[2].isEmpty()) 0 else m.groupValues[2].toInt()
        if (h > 23 || min > 59) return null
        val w = t.split(Regex("[\\s,]+")).toSet()
        fun any(vararg x: String) = x.any { it in w }
        when {
            any("dupur", "দুপুর") -> { if (h in 1..5) h += 12 }
            any("bikal", "বিকাল", "sondha", "সন্ধ্যা", "pm") -> { if (h < 12) h += 12 }
            any("rat", "রাত") -> { if (h == 12) h = 0 else if (h in 6..11) h += 12 }
            any("shokal", "সকাল", "bhor", "ভোর", "am") -> { if (h == 12) h = 0 }
        }
        return Pair(h, min)
    }

    private fun setAlarm(t: String) {
        val tm = parseTime(t)
        if (tm == null) { speak("Koita baje alarm dibo? Jemon: shokal 6 tay alarm dao", true); return }
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, tm.first)
            .putExtra(AlarmClock.EXTRA_MINUTES, tm.second)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "ZENVORA")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        val mm = "%02d".format(tm.second)
        if (tryStart(i)) speak("Alarm set holo ${tm.first}:$mm", true) else speak("Alarm set hoy nai", true)
    }

    private fun setTimer(t: String) {
        val m = Regex("(\\d+)\\s*(minute|min|মিনিট|second|sec|সেকেন্ড|ghonta|ghanta|hour|ঘণ্টা|ঘন্টা)").find(t)
        if (m == null) { speak("Koto minute er timer? Jemon: 5 minute timer", true); return }
        val n = m.groupValues[1].toInt()
        val u = m.groupValues[2]
        val secs = when (u) {
            "second", "sec", "সেকেন্ড" -> n
            "hour", "ghonta", "ghanta", "ঘণ্টা", "ঘন্টা" -> n * 3600
            else -> n * 60
        }
        setTimerSeconds(secs, "ZENVORA")
        speak("Timer set holo", true)
    }

    private fun setTimerSeconds(secs: Int, label: String) {
        val i = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, secs)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        tryStart(i)
    }

    // =====================================================================
    //  Torch / volume / brightness
    // =====================================================================
    private fun torch(on: Boolean) {
        try {
            val cm = app.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            if (id == null) { speak("Flash nai", true); return }
            cm.setTorchMode(id, on)
            speak(if (on) "Torch jolche" else "Torch bondho")
        } catch (e: Exception) {
            speak("Torch kaj korlo na", true)
        }
    }

    private fun volume(t: String) {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        when {
            has(t, "full", "max", "sobcheye") ->
                am.setStreamVolume(AudioManager.STREAM_MUSIC, max, AudioManager.FLAG_SHOW_UI)
            has(t, "mute", "zero", "bondho", "বন্ধ") ->
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI)
            has(t, "kom", "down", "decrease", "কম") ->
                repeat(3) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI) }
            else ->
                repeat(3) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI) }
        }
    }

    private fun brightness(t: String) {
        if (!Settings.System.canWrite(app)) {
            speak("Brightness permission dao", true)
            startAct(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + app.packageName)))
            return
        }
        val cr = app.contentResolver
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        val cur = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128)
        val v = when {
            has(t, "full", "max") -> 255
            has(t, "kom", "down", "decrease", "কম") -> cur - 60
            else -> cur + 60
        }
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, v.coerceIn(10, 255))
    }

    // =====================================================================
    //  Screen read, media, navigate
    // =====================================================================
    private fun readScreen() {
        val a = acc()
        if (a == null) { needAccessibility(); return }
        val s = a.readScreen().trim()
        speak(if (s.isBlank()) "Screen-e porar moto kichu nai" else s.take(600), true)
    }

    private fun mediaKey(code: Int) {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun youtubeSearch(q: String) {
        speak("YouTube-e $q khujchi")
        val a = Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", q)
        val b = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q)))
        tryStart(a, b)
    }

    private fun playMusic(t: String) {
        val stop = setOf(
            "gaan", "gan", "song", "music", "chalao", "chalu", "koro", "play", "dao", "bajao",
            "গান", "চালাও", "চালু", "করো", "বাজাও"
        )
        val q = t.split(" ").filter { it !in stop }.joinToString(" ").trim()
        if (q.isBlank()) { mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY); return }
        speak("$q chalachchi")
        val a = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            .putExtra(SearchManager.QUERY, q)
        val b = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q)))
        tryStart(a, b)
    }

    private fun navigate(place: String) {
        speak("$place er jonno navigate korchi")
        val a = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(place)))
            .setPackage("com.google.android.apps.maps")
        val b = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place)))
        tryStart(a, b)
    }

    // =====================================================================
    //  Briefing / weather
    // =====================================================================
    private fun briefing() {
        val cal = Calendar.getInstance()
        val hr = cal.get(Calendar.HOUR_OF_DAY)
        val greet = if (hr < 12) "Good morning" else if (hr < 17) "Good afternoon" else "Good evening"
        val h12 = if (cal.get(Calendar.HOUR) == 0) 12 else cal.get(Calendar.HOUR)
        val mm = "%02d".format(cal.get(Calendar.MINUTE))
        val ap = if (hr < 12) "AM" else "PM"
        val bat = (app.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val msgs = NotifStore.latest(30).size
        val missed = missedCalls()
        val sb = StringBuilder("$greet boss. Ekhon $h12:$mm $ap. Battery $bat percent. ")
        sb.append(if (msgs == 0) "Kono notun message nai. " else "$msgs ta message ashche. ")
        if (missed > 0) sb.append("$missed ta miss call ache. ")
        speak(sb.toString(), true)
        weather()
    }

    private fun missedCalls(): Int {
        if (!granted(Manifest.permission.READ_CALL_LOG)) return 0
        return try {
            app.contentResolver.query(
                CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls._ID),
                CallLog.Calls.TYPE + "=? AND " + CallLog.Calls.NEW + "=1",
                arrayOf(CallLog.Calls.MISSED_TYPE.toString()), null
            )?.use { it.count } ?: 0
        } catch (e: Exception) { 0 }
    }

    @SuppressLint("MissingPermission")
    private fun lastLocation(): Location? {
        if (!granted(Manifest.permission.ACCESS_COARSE_LOCATION)) return null
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        for (p in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER)) {
            try {
                val l = lm.getLastKnownLocation(p)
                if (l != null) return l
            } catch (e: Exception) { }
        }
        return null
    }

    private fun weather() {
        val loc = lastLocation() ?: return
        Thread {
            try {
                val url = URL(
                    "https://api.open-meteo.com/v1/forecast?latitude=${loc.latitude}&longitude=${loc.longitude}" +
                        "&current=temperature_2m,weather_code&timezone=auto"
                )
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                val body = conn.inputStream.bufferedReader().readText()
                val cur = JSONObject(body).getJSONObject("current")
                val temp = cur.getDouble("temperature_2m").toInt()
                val code = cur.getInt("weather_code")
                main.post { speak("Ekhon $temp degree, ${weatherText(code)}", true) }
            } catch (e: Exception) {
                main.post { speak("Weather ana gelo na", true) }
            }
        }.start()
    }

    private fun weatherText(c: Int) = when (c) {
        0 -> "akash poriskar"
        1, 2, 3 -> "megh ache"
        45, 48 -> "kuasha"
        in 51..67 -> "brishti"
        in 71..77 -> "borof"
        in 80..82 -> "brishti"
        in 95..99 -> "bojropat shoho brishti"
        else -> "normal"
    }

    // =====================================================================
    //  Find phone
    // =====================================================================
    private fun ringPhone() {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        ringtone?.stop()
        val r = RingtoneManager.getRingtone(app, uri)
        if (r != null) {
            r.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (Build.VERSION.SDK_INT >= 28) r.isLooping = true
            r.play()
            ringtone = r
            main.postDelayed({ stopRing() }, 20000)
        }
        speak("Ami ekhane achi boss", true)
    }

    fun stopRing() {
        ringtone?.stop()
        ringtone = null
    }

    // =====================================================================
    //  Open app
    // =====================================================================
    private fun openApp(nameRaw: String): String? {
        val name = (aliases[nameRaw] ?: nameRaw).lowercase(Locale.ROOT)
        val pm = app.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
        val match = apps.firstOrNull { it.loadLabel(pm).toString().lowercase(Locale.ROOT) == name }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase(Locale.ROOT).contains(name) }
            ?: return null
        val intent = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return null
        startAct(intent)
        return match.loadLabel(pm).toString()
    }
}

// =====================================================================
//  VoiceService: shob somoy shune, "Zenvora" bole dakle uttor dey
// =====================================================================
class VoiceService : Service() {

    companion object {
        @Volatile
        var instance: VoiceService? = null
        private const val CH = "zenvora_live"
        private const val NID = 7
    }

    private val h = Handler(Looper.getMainLooper())
    private var rec: SpeechRecognizer? = null
    private var running = false
    private var listening = false
    private val restart = Runnable { listen() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        Brain.init(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startAsForeground()
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        schedule(300)
        return START_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH, "ZENVORA live", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, VoiceService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Bondho", stop
        ).build()
        val n = Notification.Builder(this, CH)
            .setContentTitle("ZENVORA shunche")
            .setContentText("'Zenvora' bole dako")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .addAction(stopAction)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NID, n)
        }
    }

    private fun schedule(delay: Long) {
        h.removeCallbacks(restart)
        h.postDelayed(restart, delay)
    }

    private fun listen() {
        if (!running || listening) return
        if (Brain.speaking) { schedule(500); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf(); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { stopSelf(); return }
        if (rec == null) {
            rec = SpeechRecognizer.createSpeechRecognizer(this).also { it.setRecognitionListener(listener) }
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Brain.lang())
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        listening = true
        try {
            rec?.startListening(i)
        } catch (e: Exception) {
            listening = false
            resetRecognizer()
            schedule(1500)
        }
    }

    private fun resetRecognizer() {
        try { rec?.destroy() } catch (e: Exception) { }
        rec = null
        listening = false
    }

    fun cancelListening() {
        try { rec?.cancel() } catch (e: Exception) { }
        listening = false
    }

    fun resumeListening() {
        if (running) schedule(300)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onResults(results: Bundle?) {
            listening = false
            process(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
            schedule(250)
        }

        override fun onError(error: Int) {
            listening = false
            when (error) {
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> { resetRecognizer(); schedule(1500) }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> stopSelf()
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                SpeechRecognizer.ERROR_SERVER -> schedule(3000)
                SpeechRecognizer.ERROR_CLIENT -> schedule(400)
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> schedule(250)
                else -> { resetRecognizer(); schedule(1000) }
            }
        }
    }

    private fun process(list: ArrayList<String>?) {
        if (list.isNullOrEmpty() || Brain.speaking) return
        val awake = System.currentTimeMillis() < Brain.awakeUntil
        if (!awake) Brain.inConversation = false
        val text = if (awake) list[0] else (list.firstOrNull { Brain.hasWake(it) } ?: return)
        val hasWake = Brain.hasWake(text)
        val rest = if (hasWake) Brain.stripWake(text) else text
        Brain.inConversation = true
        Brain.wake(15000)
        if (rest.isBlank()) {
            Brain.speak("Ji boss", true)
            return
        }
        Brain.handle(rest)
    }

    override fun onDestroy() {
        running = false
        h.removeCallbacksAndMessages(null)
        resetRecognizer()
        instance = null
        super.onDestroy()
    }
}

// =====================================================================
//  CallReceiver: incoming call-er naam bolbe
// =====================================================================
class CallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        Brain.init(context.applicationContext)
        when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING ->
                Brain.onRinging(intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER))
            TelephonyManager.EXTRA_STATE_OFFHOOK, TelephonyManager.EXTRA_STATE_IDLE ->
                Brain.onCallEnded()
        }
    }
}

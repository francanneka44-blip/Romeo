package com.ali.romeo

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

class RomeoService : Service(), TextToSpeech.OnInitListener {

    private lateinit var tts: TextToSpeech
    private var speechRecognizer: SpeechRecognizer? = null
    private var isAwake = false
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        tts = TextToSpeech(this, this)
    }

    private fun startForegroundNotification() {
        val channelId = "romeo_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "Romeo Assistant", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Romeo is Active")
            .setContentText("Listening for: Romeo, I need you")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        startForeground(1, notification)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    mainHandler.post { startListening() }
                }
                override fun onError(utteranceId: String?) {
                    mainHandler.post { startListening() }
                }
            })
            speak("Romeo system online, Sir.")
        }
    }

    private fun speak(text: String) {
        speechRecognizer?.destroy()
        val params = Bundle()
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, "ROMEO_UTTERANCE")
    }

    private fun startListening() {
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
        }

        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                mainHandler.postDelayed({ startListening() }, 800)
            }

            override fun onResults(results: Bundle?) {
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.lowercase(Locale.getDefault()) ?: ""
                handleVoiceInput(spoken)
            }
        })
        speechRecognizer?.startListening(intent)
    }

    private fun handleVoiceInput(text: String) {
        if (!isAwake) {
            if (text.contains("romeo") && (text.contains("need you") || text.contains("wake up"))) {
                isAwake = true
                speak("At your service, Sir. I'm always here when you need me.")
            } else {
                startListening()
            }
            return
        }

        isAwake = false
        val service = RomeoAccessibilityService.instance

        when {
            text.contains("go home") || text.contains("home screen") -> {
                service?.goHome()
                speak("Going to the home screen, Sir.")
            }
            text.contains("lock") && (text.contains("screen") || text.contains("phone")) -> {
                speak("Locking your phone now, Sir.")
                mainHandler.postDelayed({ service?.lockScreen() }, 1500)
            }
            text.contains("open whatsapp") -> {
                openApp("com.whatsapp", "WhatsApp")
            }
            text.contains("open youtube") -> {
                openApp("com.google.android.youtube", "YouTube")
            }
            text.contains("screen") || text.contains("what is this") || text.contains("read this") -> {
                if (service != null) {
                    service.captureScreenBase64 { base64Image ->
                        askGemini(text, base64Image)
                    }
                } else {
                    speak("Sir, please enable Romeo in your phone's Accessibility settings so I can see your screen.")
                }
            }
            else -> askGemini(text, null)
        }
    }

    private fun openApp(packageName: String, appName: String) {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            speak("Opening $appName, Sir.")
        } else {
            speak("I could not find $appName on your phone, Sir.")
        }
    }

    private fun askGemini(prompt: String, base64Image: String?) {
        thread {
            try {
                val apiKey = BuildConfig.GEMINI_API_KEY
                val url = URL("https://googleapis.com")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true

                val parts = JSONArray()
                parts.put(JSONObject().put("text", "You are Romeo, a loyal AI assistant created by Ali Fesinachi. Always call the user 'Sir'. Keep your reply natural, concise, and spoken aloud without markdown or asterisks. User said: $prompt"))
                if (base64Image != null) {
                    val inlineData = JSONObject()
                        .put("mime_type", "image/jpeg")
                        .put("data", base64Image)
                    parts.put(JSONObject().put("inline_data", inlineData))
                }

                val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                conn.outputStream.write(body.toString().toByteArray())

                val response = conn.inputStream.bufferedReader().readText()
                val reply = JSONObject(response)
                    .getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts")
                    .getJSONObject(0).getString("text")

                mainHandler.post { speak(reply) }
            } catch (e: Exception) {
                mainHandler.post { speak("Sorry Sir, I could not connect to the network right now.") }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        speechRecognizer?.destroy()
        tts.shutdown()
        super.onDestroy()
    }
}

package com.myrecorder.app

import android.app.*
import android.content.Intent
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class RecorderService : Service() {
    companion object {
        const val ACTION_START = "com.myrecorder.START"
        const val ACTION_STOP = "com.myrecorder.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "projection_data"
        private const val CHANNEL = "recorder_channel"
        private const val NOTIFICATION_ID = 7
    }

    private var projection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var worker: Thread? = null
    private val running = AtomicBoolean(false)
    private var muxerStarted = false
    private var trackIndex = -1
    private var outputFile: File? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRecording()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_START && !running.get()) {
            createChannel()
            startForeground(NOTIFICATION_ID, notification("در حال آماده‌سازی ضبط"))
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            @Suppress("DEPRECATION")
            val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
            if (data == null || resultCode != Activity.RESULT_OK) {
                stopSelf(); return START_NOT_STICKY
            }
            try {
                val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                projection = mgr.getMediaProjection(resultCode, data)
                projection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() { stopRecording() }
                }, Handler(Looper.getMainLooper()))
                startCapture()
            } catch (e: Exception) {
                stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        val sampleRate = 44100
        val channelMask = AudioFormat.CHANNEL_IN_STEREO
        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) throw IllegalStateException("AudioRecord buffer unavailable")
        val config = AudioPlaybackCaptureConfiguration.Builder(projection!!)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .build()
        audioRecord = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(minBuffer * 2)
            .setAudioPlaybackCaptureConfig(config)
            .build()
        val info = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 2)
        info.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        info.setInteger(MediaFormat.KEY_BIT_RATE, 128000)
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(info, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
        val dir = File(getExternalFilesDir(null), "Recordings").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        outputFile = File(dir, "Recording_$stamp.m4a")
        muxer = MediaMuxer(outputFile!!.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        running.set(true)
        audioRecord?.startRecording()
        worker = Thread { encodeLoop() }.also { it.start() }
    }

    private fun encodeLoop() {
        val inputBuffer = ByteArray(8192)
        val info = MediaCodec.BufferInfo()
        try {
            while (running.get()) {
                val read = audioRecord?.read(inputBuffer, 0, inputBuffer.size) ?: 0
                if (read > 0) {
                    val inputIndex = codec?.dequeueInputBuffer(10000) ?: -1
                    if (inputIndex >= 0) {
                        val buffer = codec!!.getInputBuffer(inputIndex)!!
                        buffer.clear(); buffer.put(inputBuffer, 0, read)
                        val pts = System.nanoTime() / 1000
                        codec!!.queueInputBuffer(inputIndex, 0, read, pts, 0)
                    }
                }
                drainEncoder(info, false)
            }
            val index = codec?.dequeueInputBuffer(10000) ?: -1
            if (index >= 0) codec!!.queueInputBuffer(index, 0, 0, System.nanoTime()/1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drainEncoder(info, true)
        } catch (_: Exception) {
        } finally {
            releaseResources()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun drainEncoder(info: MediaCodec.BufferInfo, end: Boolean) {
        val c = codec ?: return
        var tries = 0
        while (true) {
            val outIndex = c.dequeueOutputBuffer(info, if (end) 10000 else 0)
            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end || tries++ > 10) return
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    trackIndex = muxer!!.addTrack(c.outputFormat)
                    muxer!!.start(); muxerStarted = true
                }
                outIndex >= 0 -> {
                    val out = c.getOutputBuffer(outIndex)
                    if (out != null && info.size > 0 && muxerStarted) {
                        out.position(info.offset); out.limit(info.offset + info.size)
                        muxer!!.writeSampleData(trackIndex, out, info)
                    }
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    c.releaseOutputBuffer(outIndex, false)
                    if (eos) return
                }
            }
        }
    }

    private fun stopRecording() {
        if (!running.getAndSet(false)) {
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return
        }
        try { audioRecord?.stop() } catch (_: Exception) {}
    }

    private fun releaseResources() {
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        try { codec?.stop(); codec?.release() } catch (_: Exception) {}
        codec = null
        try { if (muxerStarted) muxer?.stop(); muxer?.release() } catch (_: Exception) {}
        muxer = null; muxerStarted = false
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "ضبط صدای داخلی", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return builder.setContentTitle("My Recorder").setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true).build()
    }

    override fun onDestroy() {
        stopRecording()
        super.onDestroy()
    }
}

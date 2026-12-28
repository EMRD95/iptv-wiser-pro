package dev.openstream.tv.ui.common

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.openstream.tv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Lightweight built-in download speed test dialog for diagnosing buffering on phones and TV boxes. */
object SpeedTestDialog {

    data class Result(val mbps: Double, val latencyMs: Long, val bytes: Long, val elapsedMs: Long)

    private const val TEST_URL = "https://speed.cloudflare.com/__down?bytes=5000000"

    fun show(activity: AppCompatActivity) {
        var job: Job? = null
        val dialog = MaterialAlertDialogBuilder(activity, R.style.Theme_OpenStream_Dialog)
            .setTitle(R.string.speed_test_title)
            .setMessage(R.string.speed_test_running)
            .setNegativeButton(R.string.close) { _, _ -> job?.cancel() }
            .setOnDismissListener { job?.cancel() }
            .show()

        job = activity.lifecycleScope.launch {
            val res = runCatching {
                withContext(Dispatchers.IO) { measure() }
            }
            if (activity.isFinishing || activity.isDestroyed || !dialog.isShowing) return@launch
            res.onSuccess { r ->
                val quality = when {
                    r.mbps >= 25.0 -> activity.getString(R.string.speed_test_quality_4k)
                    r.mbps >= 8.0 -> activity.getString(R.string.speed_test_quality_hd)
                    else -> activity.getString(R.string.speed_test_quality_low)
                }
                dialog.setMessage(
                    activity.getString(
                        R.string.speed_test_result,
                        r.mbps,
                        r.latencyMs,
                        quality
                    )
                )
            }.onFailure { e ->
                dialog.setMessage(activity.getString(R.string.speed_test_error, e.message ?: "network"))
            }
        }
    }

    private fun measure(): Result {
        val client = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder().url(TEST_URL).header("User-Agent", "OpenStreamTV/1.0").build()
        val startReq = System.nanoTime()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
            val ttfbMs = ((System.nanoTime() - startReq) / 1_000_000L).coerceAtLeast(1L)
            val startDl = System.nanoTime()
            val body = resp.body ?: throw java.io.IOException("Empty response")
            val buf = ByteArray(65_536)
            var total = 0L
            body.byteStream().use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                }
            }
            val elapsedMs = ((System.nanoTime() - startDl) / 1_000_000L).coerceAtLeast(1L)
            val mbps = (total * 8.0) / (elapsedMs / 1000.0) / 1_000_000.0
            return Result(mbps, ttfbMs, total, elapsedMs)
        }
    }
}

package dev.openstream.tv.ui.player

import android.content.Context
import java.io.File

/**
 * libmpv's FFmpeg (mbedtls) has no CA store on Android, so TLS verification needs a PEM bundle.
 * Android keeps its trusted roots in `/system/etc/security/cacerts` (one PEM per file); they are
 * concatenated once into a bundle in the app's no-backup directory.
 */
object MpvCertificates {

    private const val SYSTEM_CACERTS = "/system/etc/security/cacerts"

    @Volatile
    private var cached: File? = null

    @Synchronized
    fun bundle(context: Context): File? {
        cached?.takeIf { it.isFile && it.length() > 0 }?.let { return it }
        return try {
            val dir = File(SYSTEM_CACERTS)
            val files = dir.listFiles() ?: return null
            val sb = StringBuilder()
            for (f in files.sortedBy { it.name }) {
                if (!f.isFile) continue
                val pem = f.readText(Charsets.US_ASCII)
                if (pem.contains("BEGIN CERTIFICATE")) {
                    sb.append(pem)
                    sb.append('\n')
                }
            }
            if (sb.isEmpty()) return null
            val target = File(context.noBackupFilesDir, "mpv-roots.pem")
            if (!target.isFile || target.length() == 0L) {
                val tmp = File.createTempFile("roots", ".pem", context.noBackupFilesDir)
                tmp.writeText(sb.toString(), Charsets.US_ASCII)
                if (!tmp.renameTo(target)) {
                    tmp.delete()
                    return null
                }
            }
            cached = target
            target
        } catch (e: Exception) {
            null
        }
    }

    /** Only for tests / manual invalidation. */
    fun clearCache() {
        cached = null
    }
}

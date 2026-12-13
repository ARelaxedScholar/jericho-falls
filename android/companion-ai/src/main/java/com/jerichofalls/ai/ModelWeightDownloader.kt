package com.jerichofalls.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Google Play Device & Network Abuse policy-compliant model weight downloader
 * (`SPEC.md` §1, §5.7).
 *
 * Strictly downloads **non-executable data weights only** (`.onnx`, `.tflite`,
 * `.litertlm`) into `context.filesDir/ai_models/` and verifies exact SHA-256
 * digests before atomically promoting the file. Executable `.so`, `.dex`,
 * `.jar`, and `.apk` files are unconditionally rejected.
 */
class ModelWeightDownloader(private val context: Context) {

    companion object {
        private val ALLOWED_EXTENSIONS = setOf(".onnx", ".tflite", ".litertlm")
        private const val MODELS_DIR = "ai_models"
        private const val BUFFER_BYTES = 16 * 1024
    }

    data class ModelWeightSpec(
        val modelId: String,
        val fileName: String,
        val downloadUrl: String,
        val expectedSha256Hex: String,
    )

    fun modelsDir(): File = File(context.filesDir, MODELS_DIR).apply { mkdirs() }

    fun listInstalledModelIds(): List<String> =
        modelsDir()
            .listFiles()
            ?.filter { file ->
                file.isFile && ALLOWED_EXTENSIONS.any { ext -> file.name.lowercase().endsWith(ext) }
            }
            ?.map { it.nameWithoutExtension }
            ?.sorted()
            ?: emptyList()

    /**
     * Download and SHA-256 verify a single data-only model weight file.
     */
    suspend fun downloadVerified(spec: ModelWeightSpec): Result<File> = withContext(Dispatchers.IO) {
        val lowerName = spec.fileName.lowercase()
        if (spec.fileName.contains("..") ||
            spec.fileName.contains('/') ||
            spec.fileName.contains('\\') ||
            ALLOWED_EXTENSIONS.none { lowerName.endsWith(it) }
        ) {
            return@withContext Result.failure(
                SecurityException("Refused non-weight or unsafe filename: ${spec.fileName}"),
            )
        }
        if (!spec.downloadUrl.startsWith("https://")) {
            return@withContext Result.failure(
                SecurityException("Refused non-HTTPS model URL"),
            )
        }

        val target = File(modelsDir(), spec.fileName)
        val tmp = File(modelsDir(), "${spec.fileName}.part")

        runCatching {
            val conn = (URL(spec.downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
            }
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                if (conn.responseCode !in 200..299) {
                    error("HTTP ${conn.responseCode} downloading ${spec.modelId}")
                }
                conn.inputStream.use { input ->
                    tmp.outputStream().use { output ->
                        val buf = ByteArray(BUFFER_BYTES)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            digest.update(buf, 0, read)
                            output.write(buf, 0, read)
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }

            val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualHex.equals(spec.expectedSha256Hex.trim(), ignoreCase = true)) {
                tmp.delete()
                throw SecurityException(
                    "SHA-256 mismatch for ${spec.modelId}: expected=${spec.expectedSha256Hex}, actual=$actualHex",
                )
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            target
        }.onFailure {
            tmp.delete()
        }
    }
}

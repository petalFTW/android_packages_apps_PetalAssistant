package org.petalos.assistant

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Network is used only by the explicit setup operation; inference verifies local assets. */
class ModelPacks(private val context: Context) {
    data class Asset(val path: String, val url: String, val hash: String)
    private val client = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()
    val cancelled = AtomicBoolean(false)
    @Volatile private var call: okhttp3.Call? = null
    private fun entries(pack: String): List<Asset> {
        if (pack == "chat") {
            val q = JSONObject(context.assets.open("runtime.lock.json").bufferedReader().use { it.readText() }).getJSONObject("qwen")
            return listOf(Asset("model.gguf", "https://huggingface.co/${q.getString("repo")}/resolve/${q.getString("revision")}/${q.getString("file")}", q.getString("sha256")))
        }
        require(pack in listOf("kokoro", "moonshine", "moonshine.medium", "zipvoice", "chatterbox", "qwen.tts", "supertonic"))
        val array = JSONObject(context.assets.open("$pack.assets.lock.json").bufferedReader().use { it.readText() }).getJSONArray("files")
        return (0 until array.length()).map {
            val e = array.getJSONObject(it)
            val name = if (pack == "kokoro") e.getString("file") else e.getString("name")
            val folder = when (pack) { "kokoro" -> "kokoro"; "zipvoice" -> "zipvoice"; "chatterbox" -> "chatterbox"; "qwen.tts" -> "qwen-tts"; "supertonic" -> "supertonic"; "moonshine.medium" -> "moonshine-medium"; else -> "moonshine-tiny" }
            Asset("$folder/$name", e.optString("url", "https://download.moonshine.ai/tts/$name"), e.getString("sha256"))
        }
    }
    private fun target(asset: Asset): File = File(context.filesDir, asset.path).also {
        require(it.canonicalPath.startsWith(context.filesDir.canonicalPath + "/"))
    }
    private fun valid(file: File, hash: String): Boolean {
        if (!file.isFile) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(1024 * 1024)
            while (true) { check(!cancelled.get()) { "Setup cancelled" }; val n = stream.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == hash
    }
    fun present(pack: String) = entries(pack).all { target(it).isFile }
    fun verify(pack: String) { entries(pack).forEach { check(valid(target(it), it.hash)) { "${if (pack == "chat") "Chat" else "Voice"} pack missing or damaged. Open Settings to repair it." } } }
    fun install(packs: List<String>, progress: (String) -> Unit) {
        cancelled.set(false)
        packs.forEach { pack ->
            val assets = entries(pack)
            assets.forEachIndexed { index, asset ->
                check(!cancelled.get()) { "Setup cancelled" }
                progress("Checking $pack • ${index + 1}/${assets.size}")
                val file = target(asset)
                if (!valid(file, asset.hash)) {
                    val required = when (pack) { "chat" -> 3200000000L; "qwen.tts" -> 1600000000L; "supertonic" -> 800000000L; else -> 400000000L }
                    check(context.filesDir.usableSpace > required) { "Free up storage before downloading this pack." }
                    file.parentFile!!.mkdirs()
                    val part = File(file.path + ".part")
                    val request = client.newCall(Request.Builder().url(asset.url).build()); call = request
                    try {
                        request.execute().use { response ->
                            check(response.isSuccessful) { "Download failed (${response.code}). Try again." }
                            val body = response.body ?: error("Empty download")
                            body.byteStream().use { input -> part.outputStream().use { out ->
                                val buffer = ByteArray(65536); var total = 0L; var update = 0L
                                while (true) {
                                    check(!cancelled.get()) { "Setup cancelled" }
                                    val n = input.read(buffer); if (n < 0) break
                                    out.write(buffer, 0, n); total += n
                                    if (total - update >= 4 * 1024 * 1024) { update = total; progress("Downloading $pack • ${total / 1048576} MB") }
                                }
                            } }
                        }
                        check(valid(part, asset.hash)) { "Download checksum mismatch. Please retry." }
                        check(part.renameTo(file)) { "Could not activate model file" }
                    } finally { call = null; if (part.exists()) part.delete() }
                }
            }
            verify(pack)
            progress("$pack pack verified")
        }
    }
    fun cancel() { cancelled.set(true); call?.cancel() }
}

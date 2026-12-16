package com.aniket.melodify.app.data.audiobook

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Dedicated model traffic, without credentials, cookies, or the playback client's headers. */
internal class PdfNativeModelInstaller(context: Context, root: File = File(context.noBackupFilesDir, "pdf-models")) {
    private val store = PdfModelInstallStore(root)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    enum class Pack(val spec: PdfModelInstallStore.Spec) {
        TRANSLATION(PdfNativeModelSpecs.indic), VOICE(PdfNativeModelSpecs.edge);

        val downloadBytes: Long get() = spec.assets.sumOf { it.bytes } +
            if (this == VOICE) PdfNativeModelSpecs.pronunciation.assets.sumOf { it.bytes } else 0L
    }

    fun pronunciationReady(): File? = store.ready(PdfNativeModelSpecs.pronunciation)

    fun ready(pack: Pack): File? =
        if (pack == Pack.VOICE && pronunciationReady() == null) null else store.ready(pack.spec)

    suspend fun install(pack: Pack, allowMobile: () -> Boolean, progress: (Long, Long) -> Unit): File {
        if (pack != Pack.VOICE) return installVerified(pack.spec, allowMobile, progress)
        val frontend = PdfNativeModelSpecs.pronunciation
        val frontendBytes = frontend.assets.sumOf { it.bytes }
        val allBytes = frontendBytes + pack.spec.assets.sumOf { it.bytes }
        installVerified(frontend, allowMobile) { done, _ -> progress(done, allBytes) }
        return installVerified(pack.spec, allowMobile) { done, _ -> progress(frontendBytes + done, allBytes) }
    }

    internal suspend fun installVerified(
        spec: PdfModelInstallStore.Spec,
        allowMobile: () -> Boolean,
        progress: (Long, Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        coroutineScope {
            val network = connectivity?.activeNetwork
            fun permitted(): Boolean {
                if (network == null || network != connectivity?.activeNetwork) return false
                val caps = connectivity?.getNetworkCapabilities(network) ?: return false
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
                if (allowMobile()) return true
                return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            }
            val active = AtomicReference<Call?>()
            val watcher = launch {
                try { awaitCancellation() } finally { active.get()?.cancel() }
            }
            val http by lazy {
                val route = network ?: throw IOException("Connect to a network to download the model")
                OkHttpClient.Builder()
                    .socketFactory(route.socketFactory)
                    .dns(object : okhttp3.Dns {
                        override fun lookup(hostname: String): List<java.net.InetAddress> =
                            route.getAllByName(hostname).toList()
                    })
                    .followSslRedirects(false)
                    .readTimeout(25, TimeUnit.SECONDS)
                    .build()
            }
            try {
                store.install(spec, ::permitted, open = { url ->
                    if (!permitted()) throw IOException("Model downloads are paused on this connection")
                    val call = http.newCall(Request.Builder().url(url).build())
                    active.set(call)
                    currentCoroutineContext().ensureActive()
                    val response = call.execute()
                    val body = response.body
                    if (!response.isSuccessful || body == null) {
                        val status = response.code
                        response.close()
                        throw IOException("Model server returned HTTP $status")
                    }
                    body.byteStream()
                }, progress = progress)
            } finally {
                active.getAndSet(null)?.cancel()
                watcher.cancel()
            }
        }
    }
}

package com.mochyy.mochymusic.ai

import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

/** A request belongs to the app, so closing a sheet or skipping a song cannot lose its result. */
internal object AiCacheManager {
    private val pending = mutableMapOf<File, Deferred<String>>()

    suspend fun getOrFetch(
        directory: File,
        scope: CoroutineScope,
        songId: String,
        feature: String,
        valid: (String) -> Boolean,
        fetch: suspend () -> String,
    ): String = withContext(Dispatchers.IO) {
        val file = File(directory, UUID.nameUUIDFromBytes("$feature\n$songId".toByteArray()).toString())
        val request = synchronized(pending) {
            pending[file] ?: scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
                if (file.isFile && file.length() in 1L..256_000L) {
                    file.readText().takeIf(valid)?.let { return@async it }
                }
                val result = fetch()
                if (!valid(result)) throw IOException("Invalid Gemini response")
                if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
                    throw IOException("Cache unavailable")
                }
                val temp = File(directory, file.name + ".tmp")
                try {
                    temp.writeText(result)
                    if (!temp.renameTo(file)) throw IOException("Cache write failed")
                } finally {
                    temp.delete()
                }
                result
            }.also { job ->
                pending[file] = job
                job.invokeOnCompletion { synchronized(pending) { pending.remove(file) } }
                job.start()
            }
        }
        request.await()
    }
}

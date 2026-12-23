package com.mochyy.mochymusic.ai

import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Test

class AiCacheManagerTest {
    @Test
    fun concurrentRequestsAndOfflineReplay() = runBlocking {
        val dir = Files.createTempDirectory("gemini-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val requests = AtomicInteger()
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            suspend fun load() = AiCacheManager.getOrFetch(dir, scope, "../song/1", "mood", { it == "happy" }) {
                requests.incrementAndGet()
                started.complete(Unit)
                finish.await()
                "happy"
            }

            val first = async { load() }
            started.await()
            first.cancelAndJoin()
            val repeated = List(16) { async { load() } }
            finish.complete(Unit)
            check(repeated.awaitAll().all { it == "happy" } && requests.get() == 1)
            check(dir.listFiles()!!.single().readText() == "happy")
            check(AiCacheManager.getOrFetch(dir, scope, "../song/1", "mood", { true }) { error("offline") } == "happy")
            check(AiCacheManager.getOrFetch(dir, scope, "../song/1", "translation", { true }) { "bài hát" } == "bài hát")
            check(AiCacheManager.getOrFetch(dir, scope, "song/2", "mood", { true }) { "focus" } == "focus")
            val failure = runCatching {
                AiCacheManager.getOrFetch(dir, scope, "song/3", "mood", { it == "happy" }) { "not a mood" }
            }
            check(failure.exceptionOrNull() is IOException)
            check(dir.listFiles()!!.size == 3)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}

package com.neatcode.tabgreater.core.exchange.binance

import com.neatcode.tabgreater.core.exchange.ws.ExchangeSocket
import com.neatcode.tabgreater.core.exchange.ws.SubscriptionBook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicInteger

/** One ref-counted and paced connection for a single Binance stream endpoint. */
internal class BinanceStreams(
    private val client: OkHttpClient,
    private val scope: CoroutineScope,
    private val url: String,
    private val name: String,
    private val logger: (String) -> Unit,
) {
    private val lock = Any()
    private var session: Session? = null
    private val commandId = AtomicInteger()

    fun watch(streams: Set<String>): Flow<Pair<String, JsonObject>> = flow {
        val (target, acquired) = synchronized(lock) {
            val current = session ?: Session().also { session = it }
            val acquired = current.book.acquire(streams)
            if (acquired.wasEmpty) current.socket.connect()
            current to acquired
        }
        try {
            target.socket.messages
                .onSubscription { target.book.queueSubscribe(acquired.fresh) }
                .collect { text ->
                    val root = runCatching { binanceJson.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return@collect
                    val key = (root["stream"] as? JsonPrimitive)?.content ?: return@collect
                    if (key !in streams) return@collect
                    val data = root["data"] as? JsonObject ?: return@collect
                    emit(key to data)
                }
        } finally {
            synchronized(lock) {
                val released = target.book.release(streams)
                if (released.isEmpty) {
                    session = null
                    target.book.clearPending()
                    target.socket.close()
                } else {
                    target.book.queueUnsubscribe(released.gone)
                }
            }
        }
    }

    private inner class Session {
        val socket = ExchangeSocket(client, url, name, scope, minSendGapMs = 250, logger = logger)
        val book: SubscriptionBook = SubscriptionBook(scope, onFlush = ::flush)

        init {
            socket.onConnected = { book.resubscribeAll() }
        }

        private fun flush(subscribe: List<String>, unsubscribe: List<String>): Unit = synchronized(lock) {
            if (session !== this) return@synchronized
            val active = book.active.toSet()
            // The sender paces commands and discards any still queued when this handshake drops.
            send("UNSUBSCRIBE", unsubscribe.filterNot(active::contains))
            send("SUBSCRIBE", subscribe.filter(active::contains))
        }

        private fun send(method: String, streams: List<String>) {
            for (batch in streams.chunked(200)) {
                val command = buildJsonObject {
                    put("method", method)
                    putJsonArray("params") { for (stream in batch) add(stream) }
                    put("id", commandId.incrementAndGet())
                }
                socket.sendOnCurrentSession(command.toString())
            }
        }
    }
}

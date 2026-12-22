package com.tailgunnerx.frameextractor

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay

data class FrameRequest(val positionUs: Long, val fullResolution: Boolean)

/**
 * Decodes one frame at a time, always moving on to the newest request.
 *
 * The channel is conflated, so it holds at most the newest request. Only the loop in [run] may
 * receive from it: receiving anywhere else (even `tryReceive()` to peek) discards that request.
 */
class FrameDecodeLoop<T : Any>(
    private val decode: suspend (FrameRequest) -> T?,
    private val publish: suspend (T) -> Unit,
) {
    private val requests = Channel<FrameRequest>(Channel.CONFLATED)
    @Volatile private var newest: FrameRequest? = null

    fun request(request: FrameRequest) {
        newest = request
        requests.trySend(request)
    }

    /** Runs until cancelled. */
    suspend fun run() {
        for (request in requests) {
            var frame = decode(request)
            var retries = 0
            while (frame == null && retries < MAX_RETRIES && newest === request) {
                delay(RETRY_DELAY_MS)
                frame = decode(request)
                retries++
            }
            // Publish even if a newer request is waiting, or slow decoding would freeze the preview.
            if (frame != null) publish(frame)
        }
    }

    companion object {
        const val MAX_RETRIES = 2
        private const val RETRY_DELAY_MS = 50L
    }
}

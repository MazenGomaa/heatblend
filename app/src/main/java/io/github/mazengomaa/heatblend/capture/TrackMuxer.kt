package io.github.mazengomaa.heatblend.capture

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.nio.ByteBuffer

/** The MP4 muxer, as much of [MediaMuxer] as [TrackMuxer] uses. */
internal interface SampleMuxer {
    fun addTrack(format: MediaFormat): Int
    fun start()
    fun write(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo)
    fun stop()
    fun release()
}

internal class AndroidMuxer(private val m: MediaMuxer) : SampleMuxer {
    override fun addTrack(format: MediaFormat) = m.addTrack(format)
    override fun start() = m.start()
    override fun write(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) = m.writeSampleData(track, buf, info)
    override fun stop() = m.stop()
    override fun release() = m.release()
}

/**
 * Feeds one MP4 from the picture and the sound threads. The muxer can only start once it knows every track, so samples
 * that come before are kept (at most [maxPending]) and written then. The pictures never wait for good: when the sound
 * fails, fills the wait with pictures (a microphone that hangs at its start) or is still missing at [finish], the file
 * goes on without it ([audioDropped]). Nothing is written after [finish]. Thread safe.
 */
internal class TrackMuxer(private val muxer: SampleMuxer, private var wantAudio: Boolean, private val maxPending: Int = MAX_PENDING) {
    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private var stopped = false
    private var videoSamples = 0
    private val pending = ArrayList<Pending>()

    /** The file has no sound because its track never came. */
    @Volatile var audioDropped = false
        private set

    /** Encoded bytes written into the file. */
    @Volatile var bytes = 0L
        private set

    @Synchronized
    fun addTrack(format: MediaFormat, isVideo: Boolean) {
        if (stopped || (!isVideo && audioDropped)) return
        if (isVideo) videoTrack = muxer.addTrack(format) else audioTrack = muxer.addTrack(format)
        startIfReady()
    }

    /** The microphone failed: a file still waiting for its track starts without it. */
    @Synchronized
    fun audioLost() {
        if (audioTrack < 0) dropAudio()
    }

    /** Writes one encoded sample, or keeps a copy until the muxer starts; one from before the first picture is dropped. */
    @Synchronized
    fun write(isVideo: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (stopped || info.presentationTimeUs < 0 || (!isVideo && audioDropped)) return
        if (!started && pending.size >= maxPending && videoTrack >= 0) dropAudio()
        buf.position(info.offset)
        buf.limit(info.offset + info.size)
        if (started) {
            put(isVideo, buf, info)
        } else if (pending.size < maxPending) {
            val copy = ByteBuffer.allocateDirect(info.size).put(buf).also { it.flip() }
            val i = MediaCodec.BufferInfo().also { it.set(0, info.size, info.presentationTimeUs, info.flags) }
            pending += Pending(isVideo, copy, i)
        }
    }

    /** Ends the file; whether it plays. */
    @Synchronized
    fun finish(): Boolean {
        if (!started && videoTrack >= 0) runCatching { dropAudio() }
        stopped = true
        val stopOk = started && runCatching { muxer.stop() }.isSuccess
        runCatching { muxer.release() }
        return mp4Playable(started, stopOk, videoSamples)
    }

    private fun dropAudio() {
        audioDropped = true
        wantAudio = false
        pending.removeAll { !it.video }
        startIfReady()
    }

    /** Starts the muxer once every track it waits for has its format, then writes the kept samples. */
    private fun startIfReady() {
        if (stopped || started || videoTrack < 0 || (wantAudio && audioTrack < 0)) return
        muxer.start()
        started = true
        for (p in pending) put(p.video, p.data, p.info)
        pending.clear()
    }

    private fun put(isVideo: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        muxer.write(if (isVideo) videoTrack else audioTrack, buf, info)
        bytes += info.size
        if (isVideo) videoSamples++
    }

    private class Pending(val video: Boolean, val data: ByteBuffer, val info: MediaCodec.BufferInfo)

    private companion object {
        const val MAX_PENDING = 125 // 5 s of pictures, about 5 MB
    }
}

/** Whether the MP4 plays: its muxer wrote the index over at least one picture. An encoder that failed later does not matter. */
internal fun mp4Playable(muxerStarted: Boolean, muxerStopOk: Boolean, videoSamples: Int): Boolean =
    muxerStarted && muxerStopOk && videoSamples > 0

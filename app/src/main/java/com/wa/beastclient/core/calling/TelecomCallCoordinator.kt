package com.wa.beastclient.core.calling

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.Connection
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.util.Log
import java.util.concurrent.atomic.AtomicLong

/**
 * Registers Wupp's calls with Android's call system through Wupp's own [WuppConnectionService],
 * the way WhatsApp does. Android then treats them like phone calls:
 * - headsets, watches and cars can answer and hang up,
 * - other apps pause their sound, and a phone call can put Wupp's call on hold,
 * - pressing volume or power while a call rings silences it ([onSilenceRequested]), on the lock
 *   screen, in other apps and in Wupp,
 * - audio goes to the earpiece, speaker, Bluetooth or a wired headset.
 *
 * Every Telecom step is guarded: on a phone that refuses, Wupp still rings and talks, and
 * [CallAudioController] routes audio itself.
 */
class TelecomCallCoordinator(
    context: Context,
    private val onRemoteAnswer: (videoCall: Boolean) -> Unit,
    private val onRemoteDisconnect: () -> Unit,
    private val onEndpointsChanged: (available: Set<CallAudioRoute>, active: CallAudioRoute) -> Unit,
    private val onSessionActiveChanged: (active: Boolean) -> Unit,
    private val onSilenceRequested: () -> Unit
) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val sessionSeq = AtomicLong(0L)

    /** One call Wupp asked Android for. Android creates its connection a moment later. */
    internal class PendingCall(
        val id: Long,
        val displayName: String,
        val address: Uri,
        val incoming: Boolean,
        val isVideo: Boolean
    ) {
        /** Answered in Wupp before Android made the connection: video or not. */
        @Volatile var queuedAnswerVideo: Boolean? = null
        @Volatile var queuedActive: Boolean = false
        @Volatile var ended: Boolean = false
    }

    @Volatile
    private var registered = false

    @Volatile
    private var activeCall: PendingCall? = null

    @Volatile
    private var connection: WuppConnection? = null

    init {
        instance = this
    }

    private fun telecom(): TelecomManager? = appContext.getSystemService(TelecomManager::class.java)

    @Synchronized
    fun registerApp(): Boolean {
        if (registered) return true
        return runCatching {
            val tm = telecom() ?: return false
            val account = PhoneAccount.builder(phoneAccountHandle(appContext), ACCOUNT_LABEL)
                .setCapabilities(
                    PhoneAccount.CAPABILITY_SELF_MANAGED or
                        PhoneAccount.CAPABILITY_VIDEO_CALLING or
                        PhoneAccount.CAPABILITY_SUPPORTS_VIDEO_CALLING
                )
                .setSupportedUriSchemes(listOf(PhoneAccount.SCHEME_TEL, PhoneAccount.SCHEME_SIP))
                .build()
            tm.registerPhoneAccount(account)
            registered = true
            true
        }.onFailure { err ->
            Log.w(TAG, "Telecom registration unavailable on this device: ${err.message}")
            registered = false
        }.getOrDefault(false)
    }

    fun startCall(
        displayName: String,
        phoneDigits: String,
        peerJid: String,
        direction: CallDirection,
        isVideo: Boolean
    ) {
        disconnect(DisconnectCause.LOCAL)
        if (!registerApp()) return
        val tm = telecom() ?: return
        val handle = phoneAccountHandle(appContext)
        val call = PendingCall(
            id = sessionSeq.incrementAndGet(),
            displayName = displayName.ifBlank { ACCOUNT_LABEL },
            address = Uri.parse(buildTelecomAddressString(phoneDigits, peerJid)),
            incoming = direction == CallDirection.INCOMING,
            isVideo = isVideo
        )
        track(call)
        val videoState = if (isVideo) VideoProfile.STATE_BIDIRECTIONAL else VideoProfile.STATE_AUDIO_ONLY
        val ids = Bundle().apply { putLong(EXTRA_SESSION_ID, call.id) }
        runCatching {
            if (call.incoming) {
                if (!tm.isIncomingCallPermitted(handle)) {
                    Log.w(TAG, "Telecom won't take an incoming call now; PwrWhatsApp rings on its own")
                    dropPending(call)
                    return
                }
                tm.addNewIncomingCall(handle, Bundle(ids).apply {
                    putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, call.address)
                    putInt(TelecomManager.EXTRA_INCOMING_VIDEO_STATE, videoState)
                    putBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS, ids)
                })
            } else {
                if (!tm.isOutgoingCallPermitted(handle)) {
                    Log.w(TAG, "Telecom won't take an outgoing call now; PwrWhatsApp calls on its own")
                    dropPending(call)
                    return
                }
                tm.placeCall(call.address, Bundle().apply {
                    putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
                    putInt(TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE, videoState)
                    putBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS, ids)
                })
            }
        }.onFailure { err ->
            Log.w(TAG, "Telecom call setup failed; PwrWhatsApp carries on without it: ${err.message}")
            dropPending(call)
        }
    }

    fun markAnswered(isVideo: Boolean) {
        val call = activeCall ?: return
        val conn = connection
        if (conn == null) {
            call.queuedAnswerVideo = isVideo
            return
        }
        main.post { conn.answerLocally(isVideo) }
    }

    fun markActive() {
        val call = activeCall ?: return
        val conn = connection
        if (conn == null) {
            call.queuedActive = true
            return
        }
        main.post { conn.markActive() }
    }

    /**
     * Asks Android to move the call's audio to [route]. Returns `false` when there is no Telecom
     * call or Android doesn't offer that route; the caller then routes it with AudioManager.
     */
    fun requestAudioRoute(route: CallAudioRoute): Boolean {
        val conn = connection ?: return false
        if (route !in conn.availableRoutes) return false
        main.post { conn.requestRoute(route) }
        return true
    }

    fun disconnect(causeCode: Int) {
        val call = activeCall
        val conn = connection
        call?.ended = true
        activeCall = null
        connection = null
        if (conn != null) {
            main.post { conn.finish(DisconnectCause(causeCode)) }
            onSessionActiveChanged(false)
        }
    }

    // ---- Called by WuppConnectionService and WuppConnection (main thread) ----

    /**
     * Builds the connection Android asked for, or null when that call is already over or isn't
     * Wupp's current one. [requestedId] is the id sent with the call; some phones drop it, so
     * without one the current call is used.
     */
    internal fun createConnection(requestedId: Long): Connection? {
        val call = activeCall ?: return null
        if (call.ended || connection != null) return null
        if (requestedId > 0L && requestedId != call.id) return null
        val conn = WuppConnection(this, call.id)
        conn.connectionProperties = Connection.PROPERTY_SELF_MANAGED
        val videoCaps = if (call.isVideo) {
            Connection.CAPABILITY_SUPPORTS_VT_LOCAL_BIDIRECTIONAL or
                Connection.CAPABILITY_SUPPORTS_VT_REMOTE_BIDIRECTIONAL
        } else {
            0
        }
        conn.connectionCapabilities = Connection.CAPABILITY_MUTE or
            Connection.CAPABILITY_HOLD or
            Connection.CAPABILITY_SUPPORT_HOLD or
            videoCaps
        conn.setAudioModeIsVoip(true)
        conn.setAddress(call.address, TelecomManager.PRESENTATION_ALLOWED)
        conn.setCallerDisplayName(call.displayName, TelecomManager.PRESENTATION_ALLOWED)
        conn.videoState = if (call.isVideo) VideoProfile.STATE_BIDIRECTIONAL else VideoProfile.STATE_AUDIO_ONLY
        if (call.incoming) conn.setRinging() else conn.setDialing()
        connection = conn
        onSessionActiveChanged(true)
        // Anything Wupp did before Android was ready, done once the connection is handed over.
        main.post {
            if (connection !== conn) return@post
            call.queuedAnswerVideo?.let { conn.answerLocally(it) }
            if (call.queuedActive) conn.markActive()
        }
        return conn
    }

    internal fun onConnectionFailed(requestedId: Long) {
        val call = activeCall ?: return
        if (requestedId > 0L && requestedId != call.id) return
        Log.w(TAG, "Telecom couldn't create the call; PwrWhatsApp carries on without it")
        dropPending(call)
    }

    internal fun onConnectionAnswered(sessionId: Long, videoCall: Boolean) {
        if (isCurrent(sessionId)) onRemoteAnswer(videoCall)
    }

    /** Hung up or rejected outside Wupp's screen: a headset, a watch, a car, or the system. */
    internal fun onConnectionEnded(sessionId: Long, conn: WuppConnection, causeCode: Int) {
        val wasCurrent = isCurrent(sessionId) && connection === conn
        conn.finish(DisconnectCause(causeCode))
        if (!wasCurrent) return
        activeCall?.ended = true
        activeCall = null
        connection = null
        onSessionActiveChanged(false)
        onRemoteDisconnect()
    }

    /** Volume or power pressed while the call rings. */
    internal fun onConnectionSilence(sessionId: Long) {
        if (isCurrent(sessionId)) onSilenceRequested()
    }

    internal fun onConnectionRoutes(sessionId: Long, available: Set<CallAudioRoute>, active: CallAudioRoute?) {
        if (!isCurrent(sessionId)) return
        val routes = available.toMutableSet()
        val current = active ?: routes.firstOrNull() ?: CallAudioRoute.EARPIECE
        routes.add(current)
        onEndpointsChanged(routes, current)
    }

    /** Makes [call] the one Android's connection belongs to. Tests use it without Telecom. */
    internal fun track(call: PendingCall) {
        activeCall = call
    }

    private fun isCurrent(sessionId: Long): Boolean = activeCall?.id == sessionId

    private fun dropPending(call: PendingCall) {
        if (activeCall === call) {
            call.ended = true
            activeCall = null
        }
    }

    companion object {
        private const val TAG = "TelecomCallCoordinator"
        private const val ACCOUNT_ID = "wupp_voip"

        /** App name Android shows for Wupp's calls. A brand name, so not translated. */
        private const val ACCOUNT_LABEL = "PwrWhatsApp"
        internal const val EXTRA_SESSION_ID = "com.wa.beastclient.call.SESSION_ID"

        @Volatile
        internal var instance: TelecomCallCoordinator? = null
            private set

        internal fun phoneAccountHandle(context: Context) = PhoneAccountHandle(
            ComponentName(context, WuppConnectionService::class.java),
            ACCOUNT_ID
        )
    }
}

/** Android's call audio endpoint types (`android.telecom.CallEndpoint.TYPE_*`). */
internal object TelecomEndpointType {
    const val UNKNOWN = -1
    const val EARPIECE = 1
    const val BLUETOOTH = 2
    const val WIRED_HEADSET = 3
    const val SPEAKER = 4
    const val STREAMING = 5
}

internal fun mapTelecomEndpointTypeToRoute(endpointType: Int): CallAudioRoute? = when (endpointType) {
    TelecomEndpointType.EARPIECE -> CallAudioRoute.EARPIECE
    TelecomEndpointType.SPEAKER -> CallAudioRoute.SPEAKER
    TelecomEndpointType.BLUETOOTH -> CallAudioRoute.BLUETOOTH
    TelecomEndpointType.WIRED_HEADSET -> CallAudioRoute.WIRED_HEADSET
    else -> null
}

internal fun mapRouteToTelecomEndpointType(route: CallAudioRoute): Int = when (route) {
    CallAudioRoute.EARPIECE -> TelecomEndpointType.EARPIECE
    CallAudioRoute.SPEAKER -> TelecomEndpointType.SPEAKER
    CallAudioRoute.BLUETOOTH -> TelecomEndpointType.BLUETOOTH
    CallAudioRoute.WIRED_HEADSET -> TelecomEndpointType.WIRED_HEADSET
}

internal fun buildTelecomAddressString(phoneDigits: String, peerJid: String): String {
    val cleanDigits = phoneDigits.filter { it.isDigit() }
    if (cleanDigits.isNotEmpty()) {
        return "tel:+$cleanDigits"
    }
    val rawHandle = peerJid.substringBefore("@").filter { it.isLetterOrDigit() || it == '_' || it == '-' }
    val safeHandle = rawHandle.ifBlank { "peer" }
    return "sip:$safeHandle@wupp.local"
}

internal fun resolveTelecomDisconnectCause(
    reason: String,
    wasAnswered: Boolean,
    wasIncoming: Boolean
): Int = when (reason.trim().lowercase()) {
    "rejected", "declined" -> DisconnectCause.REJECTED
    "busy" -> DisconnectCause.BUSY
    "missed", "timeout", "unanswered" -> DisconnectCause.MISSED
    "answered_elsewhere" -> DisconnectCause.ANSWERED_ELSEWHERE
    "error", "failed" -> DisconnectCause.ERROR
    "local" -> if (wasIncoming && !wasAnswered) DisconnectCause.REJECTED else DisconnectCause.LOCAL
    else -> DisconnectCause.REMOTE
}

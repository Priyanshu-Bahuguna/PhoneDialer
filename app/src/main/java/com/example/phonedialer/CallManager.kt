package com.example.phonedialer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.InCallService
import android.util.Log
import java.util.concurrent.Executors

/**
 * Singleton to manage the current active call and bridge the UI with Telecom InCallService.
 */
object CallManager {
    private const val TAG = "PhoneDialer_CallMgr"
    var currentCall: Call? = null
    var inCallService: InCallService? = null
    var currentAudioState: CallAudioState? = null
    
    // For Android 14+ endpoints
    var currentEndpoint: CallEndpoint? = null
    var availableEndpoints: List<CallEndpoint> = emptyList()
    
    // Callback to notify the UI when a call is added or removed, or audio changes
    var onCallChanged: (() -> Unit)? = null
    var onAudioStateChanged: ((CallAudioState) -> Unit)? = null
    var onEndpointChanged: ((CallEndpoint) -> Unit)? = null

    fun answer() {
        Log.d(TAG, "answer() called")
        currentCall?.answer(0)
    }

    fun disconnect() {
        Log.d(TAG, "disconnect() called")
        currentCall?.disconnect()
    }
    
    fun mute(isMuted: Boolean) {
        Log.d(TAG, "mute($isMuted) called")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            inCallService?.setMuted(isMuted)
        } else {
            inCallService?.setMuted(isMuted)
        }
    }
    
    fun speaker(isSpeakerOn: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // If turning OFF speaker, favor Bluetooth if available
            val target = if (!isSpeakerOn) {
                availableEndpoints.find { it.endpointType == CallEndpoint.TYPE_BLUETOOTH }
                    ?: availableEndpoints.find { it.endpointType == CallEndpoint.TYPE_EARPIECE }
                    ?: availableEndpoints.find { it.endpointType == CallEndpoint.TYPE_WIRED_HEADSET }
            } else {
                availableEndpoints.find { it.endpointType == CallEndpoint.TYPE_SPEAKER }
            }
            
            target?.let {
                inCallService?.requestCallEndpointChange(it, Executors.newSingleThreadExecutor(), object : android.os.OutcomeReceiver<Void, android.telecom.CallEndpointException> {
                    override fun onResult(result: Void?) {}
                    override fun onError(error: android.telecom.CallEndpointException) {}
                })
            }
        } else {
            // Legacy toggling
            val targetRoute = if (isSpeakerOn) {
                CallAudioState.ROUTE_SPEAKER
            } else {
                // If turning OFF speaker, favor Bluetooth if supported
                val state = inCallService?.callAudioState
                if (state != null && (state.supportedRouteMask and CallAudioState.ROUTE_BLUETOOTH) != 0) {
                    CallAudioState.ROUTE_BLUETOOTH
                } else {
                    CallAudioState.ROUTE_EARPIECE
                }
            }
            
            inCallService?.let {
                it.setAudioRoute(targetRoute)
                if (it.callAudioState?.route != targetRoute) {
                    it.setAudioRoute(targetRoute)
                }
            }
        }
    }
    
    fun hold(isHeld: Boolean) {
        if (isHeld) currentCall?.hold() else currentCall?.unhold()
    }

    fun switchAudioRoute() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val service = inCallService ?: return
            val current = currentEndpoint ?: return
            val available = availableEndpoints.takeIf { it.isNotEmpty() } ?: return
            android.util.Log.d("AudioCheck", "switchAudioRoute (API 34+): current=${current.endpointType}, availableCount=${available.size}")
            
            // Full cycling order: Bluetooth first if available, then Speaker, then Earpiece, then Wired
            val types = listOf(
                CallEndpoint.TYPE_BLUETOOTH,
                CallEndpoint.TYPE_SPEAKER,
                CallEndpoint.TYPE_EARPIECE,
                CallEndpoint.TYPE_WIRED_HEADSET
            )
            
            val currentIndex = types.indexOf(current.endpointType)
            for (i in 1..types.size) {
                val targetType = types[(currentIndex + i) % types.size]
                val targetEndpoint = available.find { it.endpointType == targetType }
                if (targetEndpoint != null) {
                    android.util.Log.d("AudioCheck", "Requesting endpoint change to: $targetType")
                    service.requestCallEndpointChange(targetEndpoint, Executors.newSingleThreadExecutor(), object : android.os.OutcomeReceiver<Void, android.telecom.CallEndpointException> {
                        override fun onResult(result: Void?) {
                            android.util.Log.d("AudioCheck", "Endpoint change success")
                        }
                        override fun onError(error: android.telecom.CallEndpointException) {
                            android.util.Log.e("AudioCheck", "Endpoint change error: ${error.message}")
                        }
                    })
                    break
                }
            }
        } else {
            val service = inCallService ?: return
            val state = service.callAudioState ?: return
            val supportedMask = state.supportedRouteMask
            val currentRoute = state.route
            android.util.Log.d("AudioCheck", "switchAudioRoute (Legacy): current=$currentRoute, mask=$supportedMask")

            // Full cycling order for legacy: Bluetooth -> Speaker -> Earpiece -> Wired
            val routes = listOf(
                CallAudioState.ROUTE_BLUETOOTH,
                CallAudioState.ROUTE_SPEAKER,
                CallAudioState.ROUTE_EARPIECE,
                CallAudioState.ROUTE_WIRED_HEADSET
            )

            val currentIndex = routes.indexOf(currentRoute)
            for (i in 1..routes.size) {
                val nextRoute = routes[(currentIndex + i) % routes.size]
                if ((supportedMask and nextRoute) != 0) {
                    android.util.Log.d("AudioCheck", "Setting audio route to: $nextRoute")
                    service.setAudioRoute(nextRoute)
                    break
                }
            }
        }
    }

    fun playDtmf(digit: Char) {
        currentCall?.playDtmfTone(digit)
    }

    fun stopDtmf() {
        currentCall?.stopDtmfTone()
    }
}

class PhoneDialerInCallService : InCallService() {
    private var callStartTime: Long = 0

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            Log.d("PhoneDialer_CallSvc", "onStateChanged: state=$state")
            if (state == Call.STATE_ACTIVE && callStartTime == 0L) {
                callStartTime = System.currentTimeMillis()
                showActiveCallNotification(call)
            }
            CallManager.onCallChanged?.invoke()
        }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        Log.d("PhoneDialer_CallSvc", "onCallAdded: $call")
        CallManager.currentCall = call
        CallManager.inCallService = this
        callStartTime = 0
        call.registerCallback(callCallback)
        
        if (call.state == Call.STATE_RINGING) {
            showIncomingCallNotification(call)
        }
        
        // Always launch MainActivity to show the appropriate call UI (Incoming or Active)
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("EXTRA_NEW_CALL", true)
        }
        startActivity(intent)

        CallManager.onCallChanged?.invoke()
    }

    private fun showIncomingCallNotification(call: Call) {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return
            }
        }
        val channelId = "incoming_calls"
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Incoming Calls",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            notificationManager.createNotificationChannel(channel)
        }

        val fullScreenIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this, 0, fullScreenIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notificationBuilder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            Notification.Builder(this)
        }

        val notification = notificationBuilder
            .setContentTitle("Incoming Call")
            .setContentText(call.details.handle?.schemeSpecificPart ?: "Unknown Caller")
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setPriority(Notification.PRIORITY_MAX)
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setOngoing(true)
            .build()

        notificationManager.notify(1, notification)
    }

    private fun showActiveCallNotification(call: Call) {
        val channelId = "active_calls"
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Active Calls",
                NotificationManager.IMPORTANCE_LOW
            )
            notificationManager.createNotificationChannel(channel)
        }

        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notificationBuilder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            Notification.Builder(this)
        }

        val notification = notificationBuilder
            .setContentTitle("Active Call")
            .setContentText(call.details.handle?.schemeSpecificPart ?: "Unknown Caller")
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setWhen(callStartTime)
            .setUsesChronometer(true)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_CALL)
            .build()

        notificationManager.notify(1, notification)
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        call.unregisterCallback(callCallback)
        if (CallManager.currentCall == call) {
            CallManager.currentCall = null
            CallManager.inCallService = null
            CallManager.currentAudioState = null
            CallManager.onCallChanged?.invoke()
            
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.cancel(1)
        }
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        super.onCallAudioStateChanged(audioState)
        CallManager.currentAudioState = audioState
        CallManager.onAudioStateChanged?.invoke(audioState)
    }

    override fun onCallEndpointChanged(endpoint: CallEndpoint) {
        super.onCallEndpointChanged(endpoint)
        CallManager.currentEndpoint = endpoint
        CallManager.onEndpointChanged?.invoke(endpoint)
    }

    override fun onAvailableCallEndpointsChanged(endpoints: List<CallEndpoint>) {
        super.onAvailableCallEndpointsChanged(endpoints)
        CallManager.availableEndpoints = endpoints
    }
}

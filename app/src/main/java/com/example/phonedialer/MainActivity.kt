package com.example.phonedialer

import android.Manifest
import android.accounts.AccountManager
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.provider.ContactsContract
import android.provider.CallLog
import android.telecom.TelecomManager
import android.app.role.RoleManager
import android.content.Context
import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telephony.SubscriptionManager
import android.telephony.SubscriptionInfo
import android.util.Log
import android.view.WindowManager
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private val TAG = "PhoneDialer"


    private enum class NavigationState { 
        DIALER, 
        CONTACTS_CONFIRM, 
        RECENT_CONFIRM, 
        CREATE_CONTACT_CONFIRM, 
        CREATING_CONTACT,
        SAVE_CONTACT_CONFIRM,
        IN_CALL,
        INCOMING_CALL,
        SIM_SELECTION,
        CONTACT_DELETE_CONFIRM,
        CONTACT_UPDATE_CONFIRM,
        UPDATING_CONTACT,
        RECENT_DELETE_CONFIRM,
        RECENT_SAVE_CONFIRM,
        IN_CALL_KEYPAD,
        CONTACTS_LIST,
        RECENT_LIST,
        SOS_SET_CONFIRM,
        SOS_CONTACT_SELECT,
        SOS_SIM_SELECT
    }

    private lateinit var tvDisplay: TextView
    private lateinit var tvSearchBar: android.widget.EditText
    private lateinit var tvMatch1: TextView
    private lateinit var tvMatch2: TextView
    private lateinit var btnCreateContact: View
    private lateinit var tvContactTitle: TextView
    private lateinit var tvInputName: android.widget.EditText
    private lateinit var tvInputNumber: android.widget.EditText
    private lateinit var rvContacts: RecyclerView
    private lateinit var rvRecent: RecyclerView
    private lateinit var dialerLayout: View
    private lateinit var contactsContainer: View
    private lateinit var recentContainer: View
    private lateinit var createContactContainer: View
    private lateinit var formKeypadGrid: View
    private lateinit var inCallContainer: View
    private lateinit var tvCallStatus: TextView
    private lateinit var tvInCallName: TextView
    private lateinit var tvInCallNumber: TextView
    private lateinit var tvCallTimer: TextView
    private lateinit var btnMute: View
    private lateinit var btnSpeaker: View
    private lateinit var btnHold: View
    private lateinit var btnInCallKeypad: View
    private lateinit var btnDisconnect: View
    private lateinit var incomingCallContainer: View
    private lateinit var tvIncomingName: TextView
    private lateinit var tvIncomingNumber: TextView
    private lateinit var btnAnswer: View
    private lateinit var btnIgnore: View
    private lateinit var btnHide: View
    private lateinit var simSelectionContainer: View
    private lateinit var btnSim1: TextView
    private lateinit var btnSim2: TextView
    private lateinit var inCallKeypadContainer: View
    private lateinit var tvDtmfDigits: TextView
    private lateinit var btnBackFromKeypad: View
    private lateinit var btnSaveContact: View
    private lateinit var contactsAdapter: ContactsAdapter
    private lateinit var recentAdapter: ContactsAdapter
    private var allContacts: List<Contact> = emptyList()
    private var hasLoadedFullContacts = false
    private var hasLoadedFullRecent = false
    private var hasStartedLoadingFullRecent = false
    private var fullRecentList: List<Contact> = emptyList()
    private var currentLoadedRecentCount = 0
    private var previousNavStateBeforeIncoming: NavigationState? = null
    private var previousVisibilities: Map<View, Int> = emptyMap()
    private var wasLaunchedForCall = false
    private var isDisconnecting = false
    private var isUpdatingExistingContact = false
    private var isResumed = false
    private var isFirstVoiceGreetingDone = false
    private var isCallUIReady = false
    private var lastKnownRoute = -1
    private var tts: TextToSpeech? = null
    private val contactsObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            super.onChange(selfChange)
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                fetchContacts()
            }
        }
    }

    private val sessionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                "com.example.SESSION_CONTROL" -> {
                    val action = intent.getStringExtra("ACTION") ?: ""
                    Log.d(TAG, "SESSION_CONTROL received: $action")
                    isVoiceSessionActiveGlobal = (action == "START")
                    if (isVoiceSessionActiveGlobal) {
                        tts?.stop()
                        val isSosLaunch = intent.getBooleanExtra("SOS_LAUNCH", false)
                        if (!isFirstVoiceGreetingDone && !isSosLaunch) {
                            // Fix: Don't speak generic greeting during calls (Issue 1 & 2)
                            if (currentNavState != NavigationState.IN_CALL && 
                                currentNavState != NavigationState.INCOMING_CALL) {
                                isFirstVoiceGreetingDone = true
                                speak("you can give commands like dial, search contact, create new contact, and recent calls to proceed")
                            }
                        }
                    } else {
                        // Reset greeting for next session
                        isFirstVoiceGreetingDone = false
                    }
                }
                "com.example.REQUEST_CONTEXT" -> {
                    Log.d(TAG, "REQUEST_CONTEXT received")
                    reportContext("ready")
                }
            }
        }
    }

    private val voiceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == "com.example.VOICE_COMMAND") {
                Log.d(TAG, "voiceReceiver: Received broadcast command")
                handleVoiceIntent(intent)
            }
        }
    }

    private val pressedKeys = mutableSetOf<Int>()
    private var lastEnterPressTime: Long = 0
    private var enterPressCount: Int = 0
    private var currentNavState: NavigationState = NavigationState.DIALER
        set(value) {
            field = value
            broadcastNavState(value)
            reportContext("on " + value.name.lowercase().replace("_", " "))
        }

    private fun broadcastNavState(state: NavigationState) {
        val intent = Intent("com.example.phonedialer.NAV_STATE_CHANGED").apply {
            putExtra("STATE", state.name)
            if (state == NavigationState.SIM_SELECTION) {
                val carriers = getCarrierNames(this@MainActivity)
                putExtra("SIM1", carriers.first)
                putExtra("SIM2", carriers.second)
            }
            setPackage("com.example.interactive") // Target the interACTIVE app specifically
        }
        sendBroadcast(intent)
    }
    private var currentContactIndex: Int = -1
    private var currentRecentIndex: Int = -1
    private var pendingCallNumber: String? = null
    private var pendingCallName: String? = null
    private var availableSimAccounts: List<android.telecom.PhoneAccountHandle> = emptyList()
    private var selectedSimAccount: android.telecom.PhoneAccountHandle? = null
    private var matchedContactFromTenDigits: Contact? = null
    private var isNameFieldFocused: Boolean = true
    private var lastEnterHandled = false
    private val MULTI_PRESS_INTERVAL = 500L
    private val MULTI_TAP_TIMEOUT = 700L
    private var lastTappedChar: Char = '\u0000'
    private var tapCount: Int = 0
    private var currentSearchQuery: String = ""
    private var lastCharAdded: String = ""
    private var isContactSearchModeNumbers: Boolean = false
    private val MAX_LENGTH = 16
    private val CALL_PERMISSION_REQUEST_CODE = 123
    private val WRITE_CALL_LOG_PERMISSION_REQUEST_CODE = 258
    private val CALL_UTTERANCE_ID = "CALL_UTTERANCE"
    private val EXIT_UTTERANCE_ID = "EXIT_UTTERANCE"
    private val REQUEST_DEFAULT_DIALER = 1001
    private val handler = Handler(Looper.getMainLooper())
    private val sequentialRunnables = mutableListOf<Runnable>()
    private var callStartTime: Long = 0
    private var timerRunnable: Runnable? = null
    private var enterPressRunnable: Runnable? = null
    private var repeatingSpeakRunnable: Runnable? = null
    private var updateMatchesRunnable: Runnable? = null
    private val INCOMING_CALL_INTERVAL = 10000L

    private val PREFS_NAME = "SOS_PREFS"
    private val KEY_SOS_NUMBER = "sos_number"
    private val KEY_SOS_NAME = "sos_name"
    private val KEY_SOS_SIM = "sos_sim"

    private fun getSOSNumber(): String? = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_SOS_NUMBER, null)
    private fun getSOSName(): String? = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_SOS_NAME, null)
    private fun getSOSSim(): Int = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getInt(KEY_SOS_SIM, -1)

    private fun setSOSContact(name: String, number: String) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_SOS_NAME, name)
            .putString(KEY_SOS_NUMBER, number)
            .apply()
    }

    private fun setSOSSim(sim: Int) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(KEY_SOS_SIM, sim)
            .apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d(TAG, "onCreate")
        
        volumeControlStream = android.media.AudioManager.STREAM_VOICE_CALL

        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        tvDisplay = findViewById(R.id.tvDisplay)
        tvSearchBar = findViewById(R.id.tvSearchBar)
        tvMatch1 = findViewById(R.id.tvMatch1)
        tvMatch2 = findViewById(R.id.tvMatch2)
        btnCreateContact = findViewById(R.id.btnCreateContact)
        tvContactTitle = findViewById(R.id.tvContactTitle)
        tvInputName = findViewById(R.id.tvInputName)
        tvInputNumber = findViewById(R.id.tvInputNumber)
        rvContacts = findViewById(R.id.rvContacts)
        rvRecent = findViewById(R.id.rvRecent)
        dialerLayout = findViewById(R.id.dialerLayout)
        contactsContainer = findViewById(R.id.contactsContainer)
        recentContainer = findViewById(R.id.recentContainer)
        createContactContainer = findViewById(R.id.createContactContainer)
        formKeypadGrid = findViewById(R.id.formKeypadGrid)
        inCallContainer = findViewById(R.id.inCallContainer)
        tvCallStatus = findViewById(R.id.tvCallStatus)
        tvInCallName = findViewById(R.id.tvInCallName)
        tvInCallNumber = findViewById(R.id.tvInCallNumber)
        tvCallTimer = findViewById(R.id.tvCallTimer)
        btnMute = findViewById(R.id.btnMute)
        btnSpeaker = findViewById(R.id.btnSpeaker)
        btnHold = findViewById(R.id.btnHold)
        btnInCallKeypad = findViewById(R.id.btnInCallKeypad)
        btnDisconnect = findViewById(R.id.btnDisconnect)
        incomingCallContainer = findViewById(R.id.incomingCallContainer)
        tvIncomingName = findViewById(R.id.tvIncomingName)
        tvIncomingNumber = findViewById(R.id.tvIncomingNumber)
        btnAnswer = findViewById(R.id.btnAnswer)
        btnIgnore = findViewById(R.id.btnIgnore)
        btnHide = findViewById(R.id.btnHide)
        simSelectionContainer = findViewById(R.id.simSelectionContainer)
        btnSim1 = findViewById(R.id.btnSim1)
        btnSim2 = findViewById(R.id.btnSim2)
        inCallKeypadContainer = findViewById(R.id.inCallKeypadContainer)
        tvDtmfDigits = findViewById(R.id.tvDtmfDigits)
        btnBackFromKeypad = findViewById(R.id.btnBackFromKeypad)
        btnSaveContact = findViewById(R.id.btnSaveContact)
        try {
            tts = TextToSpeech(this, this)
        } catch (e: Exception) {
            android.util.Log.e("PhoneDialer", "Failed to initialize TTS", e)
        }

        setupContactsList()
        setupRecentList()
        setupKeypad()
        setupActionButtons()
        setupBackNavigation()
        setupGlobalCallListener()
        setupTouchListeners()
        
        checkDefaultDialer()

        // Populate contacts and initial suggestions
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            fetchContacts(limit = 10, sequentially = true)
        }
        updateContactMatches()
        
        val mainView = findViewById<View>(R.id.main)
        mainView.isFocusable = true
        mainView.isFocusableInTouchMode = true
        mainView.requestFocus()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            contentResolver.registerContentObserver(
                ContactsContract.Contacts.CONTENT_URI,
                true,
                contactsObserver
            )
        }

        val sessionFilter = IntentFilter().apply {
            addAction("com.example.SESSION_CONTROL")
            addAction("com.example.REQUEST_CONTEXT")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(sessionReceiver, sessionFilter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(sessionReceiver, sessionFilter)
        }

        // Check for immediate voice session flag
        if (intent?.getBooleanExtra("VOICE_SESSION", false) == true) {
            Log.d(TAG, "onCreate: VOICE_SESSION extra detected. Silencing local TTS.")
            isVoiceSessionActiveGlobal = true
        }

        if (intent?.getBooleanExtra("EXTRA_NEW_CALL", false) == true) {
            Log.d(TAG, "onCreate: EXTRA_NEW_CALL detected, app launched for call")
            wasLaunchedForCall = true
        }

        handleVoiceIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        Log.d(TAG, "onResume: isVoiceSessionActiveGlobal=$isVoiceSessionActiveGlobal")
        isResumed = true
        if (::recentContainer.isInitialized && recentContainer.visibility == View.VISIBLE) {
            fetchRecentCalls()
        }
        
        // Handle incoming call if one is active but UI is not shown
        CallManager.currentCall?.let {
            handleCallState(it)
        }
        
        val voiceFilter = IntentFilter("com.example.VOICE_COMMAND")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(voiceReceiver, voiceFilter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(voiceReceiver, voiceFilter)
        }

        broadcastNavState(currentNavState)
        reportContext("ready")
    }

    override fun onPause() {
        super.onPause()
        Log.d(TAG, "onPause")
        isResumed = false
        try {
            unregisterReceiver(voiceReceiver)
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering voiceReceiver", e)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        
        if (intent?.getBooleanExtra("EXTRA_NEW_CALL", false) == true && !isResumed) {
            Log.d(TAG, "onNewIntent: EXTRA_NEW_CALL detected from background, app launched for call")
            wasLaunchedForCall = true
        }

        if (intent?.getBooleanExtra("VOICE_SESSION", false) == true) {
            Log.d(TAG, "onNewIntent: VOICE_SESSION extra detected. Silencing local TTS.")
            isVoiceSessionActiveGlobal = true
            tts?.stop()
        }

        handleVoiceIntent(intent)
        CallManager.currentCall?.let {
            handleCallState(it)
        }
    }

    private fun handleCallState(call: Call) {
        val state = call.state
        val number = call.details.handle?.schemeSpecificPart ?: "Unknown"
        val name = getContactNameFromNumber(number) ?: number

        when (state) {
            Call.STATE_RINGING -> {
                updateLockScreenVisibility(true)
                if (currentNavState != NavigationState.INCOMING_CALL) {
                    showIncomingCall(name, number)
                }
            }
            Call.STATE_DIALING, Call.STATE_ACTIVE, Call.STATE_HOLDING, Call.STATE_CONNECTING -> {
                updateLockScreenVisibility(true)
                if (currentNavState != NavigationState.IN_CALL) {
                    showInCall(name, number)
                }
                updateCallUI(call)
            }
            Call.STATE_DISCONNECTED -> {
                updateLockScreenVisibility(false)
                if (currentNavState == NavigationState.IN_CALL || currentNavState == NavigationState.INCOMING_CALL) {
                    endCall()
                }
            }
        }
    }

    private fun getContactNameFromNumber(number: String): String? {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val lookupUri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI, 
            Uri.encode(number)
        )
        val projection = arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME)
        return try {
            contentResolver.query(lookupUri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in getContactNameFromNumber", e)
            null
        }
    }

    private fun reportContext(actionDesc: String) {
        val intent = Intent("com.example.UPDATE_UI_CONTEXT").apply {
            putExtra("SCREEN", "Phone Dialer - " + currentNavState.name)
            putExtra("ACTION_DESC", actionDesc)
            putExtra("PACKAGE", packageName) // Explicit package ID
            setPackage("com.example.interactive")
        }
        sendBroadcast(intent)
    }

    private fun handleVoiceIntent(intent: Intent?) {
        if (intent == null) return
        Log.d(TAG, "handleVoiceIntent received action: ${intent.action}")

        // Handle direct navigation state intents from VoiceAssistant
        val targetState = intent.getStringExtra("NAVIGATION_STATE")
        if (targetState != null) {
            handleIncomingVoiceNavigation(targetState, intent)
            return
        }

        if (intent.action == "com.example.VOICE_COMMAND") {
            val action = intent.getStringExtra("ACTION") ?: ""
            val data = intent.getStringExtra("DATA") ?: ""
            Log.d(TAG, "Voice Command Action: $action, Data: $data")
            
            when (action) {
                "DIAL" -> {
                    speak("speak the number")
                }
                "TYPE_NUMBER" -> {
                    val number = data.replace(Regex("[^0-9+]"), "")
                    tvDisplay.text = number
                    
                    val name = getContactNameFromNumber(number)
                    if (name != null) {
                        speak("say call to place call to $name")
                    } else {
                        speak("say call to place call to $number")
                    }
                    updateContactMatches()
                }
                "SEARCH_SCREEN" -> {
                    showContacts(false)
                    speak("opened contacts list, say a contact name to search")
                }
                "SEARCH" -> {
                    val query = data.trim()
                    if (query.isNotEmpty()) {
                        showContacts(false, preserveSOS = (currentNavState == NavigationState.SOS_CONTACT_SELECT))
                        currentSearchQuery = query
                        updateSearchUI()
                        val count = getContactMatchCount(query)
                        if (currentNavState == NavigationState.SOS_CONTACT_SELECT) {
                            speak("$count results found")
                        } else {
                            speak("$count results found. you can say next or previous to navigate through them and delete or update to perform the actions")
                        }
                    }
                }
                "NEXT" -> {
                    if (currentNavState == NavigationState.CONTACTS_LIST || currentNavState == NavigationState.SOS_CONTACT_SELECT) {
                        val total = contactsAdapter.itemCount
                        if (total == 0) return
                        
                        val oldIdx = currentContactIndex
                        if (currentContactIndex == -1) currentContactIndex = 0
                        else if (currentContactIndex < total - 1) currentContactIndex++
                        else {
                            val contact = contactsAdapter.getContactAt(currentContactIndex)
                            speak("${contact?.name} ${contact?.phoneNumber} reached end of list")
                            return
                        }
                        
                        if (oldIdx != currentContactIndex) {
                            updateContactSelection()
                        }
                    } else if (currentNavState == NavigationState.RECENT_LIST) {
                        val total = recentAdapter.itemCount
                        if (total == 0) return
                        if (currentRecentIndex < total - 1) currentRecentIndex++
                        updateRecentSelection()
                    }
                }
                "PREVIOUS" -> {
                    if (currentNavState == NavigationState.CONTACTS_LIST || currentNavState == NavigationState.SOS_CONTACT_SELECT) {
                        val total = contactsAdapter.itemCount
                        if (total == 0) return
                        
                        val oldIdx = currentContactIndex
                        if (currentContactIndex > 0) currentContactIndex--
                        else if (currentContactIndex == 0) {
                            val contact = contactsAdapter.getContactAt(currentContactIndex)
                            speak("${contact?.name} ${contact?.phoneNumber} reached top of list")
                            return
                        }
                        
                        if (oldIdx != currentContactIndex) {
                            updateContactSelection()
                        }
                    } else if (currentNavState == NavigationState.RECENT_LIST) {
                        if (currentRecentIndex > 0) currentRecentIndex--
                        updateRecentSelection()
                    }
                }
                "PERFORM_CALL" -> {
                    // Logic from original performCall but adapted for voice flow
                    val number = if (currentNavState == NavigationState.CONTACTS_LIST && currentContactIndex != -1) {
                        contactsAdapter.getContactAt(currentContactIndex)?.phoneNumber
                    } else if (currentNavState == NavigationState.RECENT_LIST && currentRecentIndex != -1) {
                        recentAdapter.getContactAt(currentRecentIndex)?.phoneNumber
                    } else {
                        tvDisplay.text.toString()
                    }

                    if (!number.isNullOrEmpty()) {
                        val carriers = getCarrierNames(this@MainActivity)
                        val telecomManager = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                        availableSimAccounts = try { telecomManager.callCapablePhoneAccounts } catch (e: SecurityException) { emptyList() }
                        
                        if (availableSimAccounts.size > 1) {
                            pendingCallNumber = number
                            pendingCallName = getContactNameFromNumber(number) ?: number
                            currentNavState = NavigationState.SIM_SELECTION
                            speak("which simm to use : ${carriers.first} or ${carriers.second}")
                        } else {
                            // Only 1 SIM or none, call directly
                            performCall(number, simSlot = 1)
                        }
                    } else {
                        speak("no number selected")
                    }
                }
                "SELECT_SIM" -> {
                    if (currentNavState == NavigationState.SOS_SIM_SELECT) {
                        val simSlot = if (data.contains("1") || data.contains(getCarrierNames(this@MainActivity).first, ignoreCase = true)) 1 else 2
                        setSOSSim(simSlot)
                        val carriers = getCarrierNames(this)
                        val label = if (simSlot == 1) carriers.first else carriers.second
                        val name = getSOSName() ?: "contact"
                        speak("emergency number set to $name on $label")
                        currentNavState = NavigationState.DIALER
                        hideContacts()
                    } else {
                        val simSlot = if (data.contains("1") || data.contains(getCarrierNames(this@MainActivity).first, ignoreCase = true)) 1 else 2
                        performCall(pendingCallNumber, simSlot = simSlot)
                    }
                }
                "CREATE_CONTACT_SCREEN" -> {
                    showCreateContact()
                }
                "TYPE_NAME" -> {
                    tvInputName.setText(data)
                    speak("name $data entered")
                    // Auto move to number
                    isNameFieldFocused = false
                    speak("speak number")
                }
                "TYPE_CONTACT_NUMBER" -> {
                    val num = data.replace(Regex("[^0-9+]"), "")
                    tvInputNumber.setText(num)
                    speak("saving ${tvInputName.text} number $num, say confirm to save or cancel to cancel it")
                    currentNavState = NavigationState.SAVE_CONTACT_CONFIRM
                }
                "SOS" -> {
                    val number = getSOSNumber()
                    if (number != null) {
                        val sim = getSOSSim()
                        if (sim != -1) performCall(number, simSlot = sim)
                        else performCall(number)
                    } else {
                        currentNavState = NavigationState.SOS_SET_CONFIRM
                        speak("you have not set an emergency number, say confirm to set it right now, or cancel to stop")
                    }
                }
                "EDIT_SOS" -> {
                    showContacts(false, preserveSOS = true)
                    currentNavState = NavigationState.SOS_CONTACT_SELECT
                    reportContext("speak contact name")
                    speak("speak contact name you want to add as an emergency number")
                }
                "CHANGE_NAME" -> {
                    isNameFieldFocused = true
                    tvInputName.setText("")
                    speak("speak name")
                }
                "CHANGE_NUMBER" -> {
                    isNameFieldFocused = false
                    tvInputNumber.setText("")
                    speak("speak number")
                }
                "SAVE_CONTACT" -> {
                    saveContact()
                }
                "OPEN_HISTORY" -> {
                    showRecent(false)
                    speak("opened call history, say next or previous to browse and call to place a call")
                }
                "UPDATE" -> {
                    if (currentNavState == NavigationState.CONTACTS_LIST && currentContactIndex != -1) {
                        val contact = contactsAdapter.getContactAt(currentContactIndex)
                        contact?.let { showUpdateContact(it) }
                    }
                }
                "CONFIRM" -> {
                    if (currentNavState == NavigationState.CONTACT_DELETE_CONFIRM) {
                        val contact = contactsAdapter.getContactAt(currentContactIndex)
                        if (contact != null) deleteContact(contact)
                    } else if (currentNavState == NavigationState.SAVE_CONTACT_CONFIRM) {
                        saveContact()
                    } else if (currentNavState == NavigationState.SOS_SET_CONFIRM) {
                        showContacts(false, preserveSOS = true)
                        currentNavState = NavigationState.SOS_CONTACT_SELECT
                        reportContext("speak contact name")
                        speak("speak contact name you want to add as an emergency number")
                    } else if (currentNavState == NavigationState.SOS_CONTACT_SELECT) {
                        val contact = if (currentContactIndex != -1) contactsAdapter.getContactAt(currentContactIndex) else null
                        if (contact != null) {
                            setSOSContact(contact.name, contact.phoneNumber ?: "")
                            val telecomManager = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                            val accounts = try { telecomManager.callCapablePhoneAccounts } catch (e: SecurityException) { emptyList() }
                            if (accounts.size > 1) {
                                currentNavState = NavigationState.SOS_SIM_SELECT
                                val carriers = getCarrierNames(this)
                                speak("which sim to set as default for emergency calling: ${carriers.first} or ${carriers.second}")
                            } else {
                                setSOSSim(1)
                                currentNavState = NavigationState.DIALER
                                speak("emergency number set to ${contact.name}")
                                hideContacts()
                            }
                        } else {
                            speak("please select a contact first using next or previous")
                        }
                    }
                }
                "DELETE" -> {
                    if (currentNavState == NavigationState.CONTACTS_LIST && currentContactIndex != -1) {
                        val contact = contactsAdapter.getContactAt(currentContactIndex)
                        contact?.let {
                            currentNavState = NavigationState.CONTACT_DELETE_CONFIRM
                            speak("say confirm to delete ${it.name} or cancel to cancel it")
                        }
                    }
                }
                "GO_BACK" -> {
                    onBackPressedDispatcher.onBackPressed()
                }
                "CANCEL" -> {
                    onBackPressedDispatcher.onBackPressed()
                }
                "GO_BACK" -> {
                    onBackPressedDispatcher.onBackPressed()
                }
                "EXIT_APP" -> {
                    finishAndRemoveTask()
                    handler.postDelayed({ System.exit(0) }, 200)
                }
            }
        }
    }

    private fun handleIncomingVoiceNavigation(targetState: String, intent: Intent) {
        when (targetState) {
            "DIALER" -> {
                hideAllExcept(dialerLayout)
                currentNavState = NavigationState.DIALER
                speakHome()
            }
            "CONTACTS_LIST" -> {
                showContacts(true)
            }
            "RECENT_LIST" -> {
                showRecent(true)
            }
            "IN_CALL" -> {
                val recipient = intent.getStringExtra("EXTRA_CALL_TARGET")
                if (intent.getBooleanExtra("AUTO_EXECUTE", false) && !recipient.isNullOrEmpty()) {
                    performCall(recipient)
                } else {
                    currentNavState = NavigationState.DIALER
                    hideAllExcept(dialerLayout)
                }
            }
        }
    }

    private fun hideAllExcept(visibleView: View) {
        dialerLayout.visibility = View.GONE
        contactsContainer.visibility = View.GONE
        recentContainer.visibility = View.GONE
        createContactContainer.visibility = View.GONE
        inCallContainer.visibility = View.GONE
        incomingCallContainer.visibility = View.GONE
        simSelectionContainer.visibility = View.GONE
        inCallKeypadContainer.visibility = View.GONE
        
        visibleView.visibility = View.VISIBLE
    }

    private fun getContactMatchCount(query: String): Int {
        return SearchUtils.filterContacts(allContacts, query).size
    }

    private fun getContactMatchSummary(query: String): String {
        val matches = SearchUtils.filterContacts(allContacts, query)
        return matches.take(3).joinToString("; ") { "${it.name}, ${it.phoneNumber}" }
    }

    private fun getCarrierNames(context: Context): Pair<String, String> {
        val subscriptionManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        return try {
            if (ActivityCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                val activeList: List<SubscriptionInfo> = subscriptionManager.activeSubscriptionInfoList ?: emptyList()
                val sim1 = activeList.find { it.simSlotIndex == 0 }?.displayName?.toString() ?: "SIM 1"
                val sim2 = activeList.find { it.simSlotIndex == 1 }?.displayName?.toString() ?: "SIM 2"
                Pair(sim1, sim2)
            } else {
                Pair("SIM 1", "SIM 2")
            }
        } catch (e: Exception) {
            Pair("SIM 1", "SIM 2")
        }
    }

    private fun setupKeypad() {
        val keypadIds = listOf(
            R.id.btn1, R.id.btn2, R.id.btn3,
            R.id.btn4, R.id.btn5, R.id.btn6,
            R.id.btn7, R.id.btn8, R.id.btn9,
            R.id.btnStar, R.id.btn0, R.id.btnHash
        )

        for (id in keypadIds) {
            val view = findViewById<View>(id)
            view.isFocusable = false
            view.isFocusableInTouchMode = false
            view.setOnClickListener { v ->
                val primaryText = (v as? android.view.ViewGroup)?.getChildAt(0) as? TextView
                primaryText?.text?.let { char ->
                    appendChar(char.toString())
                }
            }
        }

        // Setup Form Keypad Buttons (for create/update screens)
        val formKeypadIds = listOf(
            R.id.btnF1, R.id.btnF2, R.id.btnF3,
            R.id.btnF4, R.id.btnF5, R.id.btnF6,
            R.id.btnF7, R.id.btnF8, R.id.btnF9,
            R.id.btnFStar, R.id.btnF0, R.id.btnFHash
        )

        for (id in formKeypadIds) {
            val view = findViewById<View>(id)
            view.isFocusable = false
            view.isFocusableInTouchMode = false
            view.setOnClickListener { v ->
                val primaryText = (v as? android.view.ViewGroup)?.getChildAt(0) as? TextView
                primaryText?.text?.let { char ->
                    if (!isNameFieldFocused) {
                        tvInputNumber.append(char)
                        speak(char.toString())
                    }
                }
            }
        }

        // Setup In-Call Keypad Buttons
        val inCallKeypadIds = mapOf(
            R.id.btnK1 to '1', R.id.btnK2 to '2', R.id.btnK3 to '3',
            R.id.btnK4 to '4', R.id.btnK5 to '5', R.id.btnK6 to '6',
            R.id.btnK7 to '7', R.id.btnK8 to '8', R.id.btnK9 to '9',
            R.id.btnKStar to '*', R.id.btnK0 to '0', R.id.btnKHash to '#'
        )

        for ((id, digit) in inCallKeypadIds) {
            val view = findViewById<View>(id)
            view.setOnTouchListener { _, event ->
                when (event.action) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        CallManager.playDtmf(digit)
                        tvDtmfDigits.append(digit.toString())
                        true
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        CallManager.stopDtmf()
                        true
                    }
                    else -> false
                }
            }
        }
        
        btnBackFromKeypad.setOnClickListener {
            hideInCallKeypad()
        }
    }

    private fun appendChar(text: String) {
        if (tvDisplay.text.length < MAX_LENGTH) {
            tvDisplay.append(text)
            speak(text)
            updateContactMatches()
        }
    }

    private fun updateContactMatches() {
        val typedNumber = tvDisplay.text.toString()
        
        // Cancel any pending update
        updateMatchesRunnable?.let { handler.removeCallbacks(it) }

        if (typedNumber.isEmpty()) {
            tvMatch1.visibility = View.GONE
            tvMatch2.visibility = View.GONE
            btnCreateContact.visibility = View.VISIBLE
            matchedContactFromTenDigits = null
            return
        }

        // Debounce: Wait 200ms before querying
        updateMatchesRunnable = Runnable {
            Thread {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                    return@Thread
                }

                val normalizedTyped = typedNumber.replace(Regex("[^0-9+]"), "")
                val searchTarget = normalizedTyped.replace(Regex("^(\\+91|91)"), "")
                
                // 1. Exact match lookup (10 digits)
                var exactMatch: Contact? = null
                if (searchTarget.length == 10) {
                    val lookupUri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(searchTarget))
                    val projection = arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.NUMBER)
                    contentResolver.query(lookupUri, projection, null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME)
                            val numIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.NUMBER)
                            if (nameIdx != -1 && numIdx != -1) {
                                exactMatch = Contact("", cursor.getString(nameIdx), cursor.getString(numIdx))
                            }
                        }
                    }
                }

                // 2. Suggestion matches (Prefix match)
                val matchesList = mutableListOf<Contact>()
                val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
                val selection = "${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
                val selectionArgs = arrayOf("%$searchTarget%")
                contentResolver.query(uri, projection, selection, selectionArgs, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    if (nameIdx != -1 && numIdx != -1) {
                        while (cursor.moveToNext() && matchesList.size < 2) {
                            matchesList.add(Contact("", cursor.getString(nameIdx), cursor.getString(numIdx)))
                        }
                    }
                }

                runOnUiThread {
                    // Safety: Activity might be finishing or typedNumber changed
                    if (isFinishing || tvDisplay.text.toString() != typedNumber) return@runOnUiThread

                    matchedContactFromTenDigits = exactMatch
                    if (exactMatch != null) {
                        speak("found ${exactMatch?.name} ${exactMatch?.phoneNumber}")
                    }

                    if (matchesList.isNotEmpty()) {
                        tvMatch1.text = "${matchesList[0].name}: ${matchesList[0].phoneNumber}"
                        tvMatch1.visibility = View.VISIBLE
                        if (matchesList.size > 1) {
                            tvMatch2.text = "${matchesList[1].name}: ${matchesList[1].phoneNumber}"
                            tvMatch2.visibility = View.VISIBLE
                        } else {
                            tvMatch2.visibility = View.GONE
                        }
                        btnCreateContact.visibility = View.GONE
                    } else {
                        tvMatch1.visibility = View.GONE
                        tvMatch2.visibility = View.GONE
                        btnCreateContact.visibility = View.VISIBLE
                    }
                }
            }.start()
        }
        handler.postDelayed(updateMatchesRunnable!!, 200L)
    }

    private fun setupContactsList() {
        contactsAdapter = ContactsAdapter(
            emptyList(),
            onContactFetchRequest = { contact, position ->
                fetchPhoneNumberForContact(contact) { 
                    runOnUiThread {
                        contactsAdapter.notifyItemChanged(position)
                    }
                }
            },
            onContactClick = { contact ->
                if (contact.phoneNumber == null) {
                    fetchPhoneNumberForContact(contact) { number ->
                        runOnUiThread {
                            tvDisplay.text = number
                            hideContacts()
                            speak("Selected ${contact.name}")
                        }
                    }
                } else {
                    tvDisplay.text = contact.phoneNumber
                    hideContacts()
                    speak("Selected ${contact.name}")
                }
            },
            onUpdateClick = { contact ->
                currentContactIndex = allContacts.indexOf(contact)
                showUpdateContact(contact)
            },
            onDeleteClick = { contact ->
                currentContactIndex = allContacts.indexOf(contact)
                currentNavState = NavigationState.CONTACT_DELETE_CONFIRM
                speak("press enter to delete ${contact.name}, backspace to cancel")
            }
        )
        rvContacts.layoutManager = LinearLayoutManager(this)
        rvContacts.adapter = contactsAdapter

        btnCreateContact.setOnClickListener {
            showCreateContact()
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (dialerLayout.visibility == View.VISIBLE && CallManager.currentCall != null) {
                    dialerLayout.visibility = View.GONE
                    inCallContainer.visibility = View.VISIBLE
                    currentNavState = NavigationState.IN_CALL
                } else if (contactsContainer.visibility == View.VISIBLE) {
                    hideContacts()
                } else if (recentContainer.visibility == View.VISIBLE) {
                    hideRecent()
                } else if (createContactContainer.visibility == View.VISIBLE) {
                    hideCreateContact()
                } else if (simSelectionContainer.visibility == View.VISIBLE) {
                    hideSimSelection()
                } else if (inCallKeypadContainer.visibility == View.VISIBLE) {
                    hideInCallKeypad()
                } else if (inCallContainer.visibility == View.VISIBLE) {
                    endCall()
                } else if (incomingCallContainer.visibility == View.VISIBLE) {
                    hideIncomingCall(false) // Just hide, don't end
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun handleCreatingContactInput(keyCode: Int, unicodeChar: Char) {
        if (keyCode == KeyEvent.KEYCODE_PLUS || keyCode == KeyEvent.KEYCODE_EQUALS || keyCode == KeyEvent.KEYCODE_NUMPAD_ADD) {
            isNameFieldFocused = !isNameFieldFocused
            if (currentNavState == NavigationState.UPDATING_CONTACT) {
                speak(if (isNameFieldFocused) "update name" else "update number")
            } else {
                speak(if (isNameFieldFocused) "enter name" else "enter number")
            }
            return
        }

        if (isNameFieldFocused) {
            val multiTapMap = getMultiTapMap()
            if (unicodeChar in multiTapMap.keys) {
                handleMultiTap(unicodeChar, multiTapMap[unicodeChar]!!)
                return
            }
        } else {
            if (unicodeChar in '0'..'9') {
                tvInputNumber.append(unicodeChar.toString())
                speak(unicodeChar.toString())
                return
            }
        }

        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> {
                if (isNameFieldFocused) {
                    val currentName = tvInputName.text.toString()
                    if (currentName.isNotEmpty()) {
                        val removedChar = currentName.last().toString()
                        tvInputName.setText(currentName.dropLast(1))
                        speak("removed $removedChar")
                    } else {
                        hideCreateContact()
                    }
                } else {
                    val currentNumber = tvInputNumber.text.toString()
                    if (currentNumber.isNotEmpty()) {
                        val removedChar = currentNumber.last().toString()
                        tvInputNumber.setText(currentNumber.dropLast(1))
                        speak("removed $removedChar")
                    } else {
                        isNameFieldFocused = true
                        speak("enter name")
                    }
                }
            }
        }
    }

    private fun handleSaveConfirmation(keyCode: Int) {
        when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                saveContact()
                handleTripleEnterExit()
            }
            KeyEvent.KEYCODE_DEL -> {
                currentNavState = NavigationState.CREATING_CONTACT
                speak(if (isNameFieldFocused) "enter name" else "enter number")
            }
        }
    }

    private fun getMultiTapMap() = mapOf(
        '7' to emptyList<String>(),
        '8' to listOf("a", "b", "c"),
        '9' to listOf("d", "e", "f"),
        '4' to listOf("g", "h", "i"),
        '5' to listOf("j", "k", "l"),
        '6' to listOf("m", "n", "o"),
        '1' to listOf("p", "q", "r", "s"),
        '2' to listOf("t", "u", "v"),
        '3' to listOf("w", "x", "y", "z"),
        '0' to listOf(" ")
    )

    private fun handleTripleEnterExit() {
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastEnterPressTime < MULTI_PRESS_INTERVAL) {
            enterPressCount++
        } else {
            enterPressCount = 1
        }
        lastEnterPressTime = currentTime

        enterPressRunnable?.let { handler.removeCallbacks(it) }

        if (enterPressCount >= 3) {
            enterPressCount = 0
            speak("quitting phone dialer app", EXIT_UTTERANCE_ID)
        }
    }

    private fun handleContactsNavigation(keyCode: Int, unicodeChar: Char) {
        val totalContacts = contactsAdapter.itemCount
        val multiTapMap = getMultiTapMap()

        if (keyCode == KeyEvent.KEYCODE_STAR || keyCode == KeyEvent.KEYCODE_NUMPAD_MULTIPLY || unicodeChar == '*') {
            if (currentContactIndex != -1) {
                val contact = contactsAdapter.getContactAt(currentContactIndex)
                contact?.let {
                    currentNavState = NavigationState.CONTACT_DELETE_CONFIRM
                    speak("press enter to delete ${it.name}, backspace to cancel")
                }
            }
            return
        }

        if (keyCode == KeyEvent.KEYCODE_SLASH || keyCode == KeyEvent.KEYCODE_NUMPAD_DIVIDE) {
            isContactSearchModeNumbers = !isContactSearchModeNumbers
            speak(if (isContactSearchModeNumbers) "can enter numbers now" else "can enter letters now")
            return
        }

        if (isContactSearchModeNumbers) {
            if (unicodeChar in '0'..'9') {
                currentSearchQuery += unicodeChar
                updateSearchUI()
                speak(unicodeChar.toString())
                announceSearchCount()
                return
            }
        } else {
            if (unicodeChar in multiTapMap.keys) {
                handleMultiTap(unicodeChar, multiTapMap[unicodeChar]!!)
                return
            }
        }

        when (keyCode) {
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_NUMPAD_ADD -> {
                if (totalContacts == 0) return
                if (currentContactIndex == -1) {
                    currentContactIndex = 0
                } else {
                    currentContactIndex = (currentContactIndex + 1) % totalContacts
                }
                updateContactSelection()
            }
            KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> {
                if (totalContacts == 0) return
                if (currentContactIndex == -1) {
                    currentContactIndex = totalContacts - 1
                } else {
                    currentContactIndex = (currentContactIndex - 1 + totalContacts) % totalContacts
                }
                updateContactSelection()
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                val currentTime = System.currentTimeMillis()
                if (currentTime - lastEnterPressTime < MULTI_PRESS_INTERVAL) {
                    enterPressCount++
                } else {
                    enterPressCount = 1
                }
                lastEnterPressTime = currentTime

                enterPressRunnable?.let { handler.removeCallbacks(it) }

                if (enterPressCount >= 3) {
                    enterPressCount = 0
                    speak("quitting phone dialer app", EXIT_UTTERANCE_ID)
                } else {
                    if (currentContactIndex != -1) {
                        enterPressRunnable = Runnable {
                            enterPressCount = 0
                            val contact = contactsAdapter.getContactAt(currentContactIndex)
                            contact?.let {
                                performCall(it.phoneNumber)
                            }
                        }
                        handler.postDelayed(enterPressRunnable!!, MULTI_PRESS_INTERVAL)
                    } else if (currentSearchQuery.isNotEmpty()) {
                        // If no contact is selected, speak the search query
                        speak(currentSearchQuery)
                    }
                }
            }
            KeyEvent.KEYCODE_DEL -> {
                if (currentSearchQuery.isNotEmpty()) {
                    val removedChar = currentSearchQuery.last().toString()
                    currentSearchQuery = currentSearchQuery.dropLast(1)
                    updateSearchUI()
                    speak("removed $removedChar")
                    announceSearchCount()
                } else {
                    hideContacts()
                }
            }
        }
    }

    private val multiTapRunnable = Runnable {
        commitChar()
    }

    private fun handleMultiTap(char: Char, chars: List<String>) {
        if (chars.isEmpty()) return

        handler.removeCallbacks(multiTapRunnable)
        if (char == lastTappedChar) {
            tapCount = (tapCount + 1) % chars.size
            if (currentNavState == NavigationState.CREATING_CONTACT || currentNavState == NavigationState.UPDATING_CONTACT) {
                val currentText = tvInputName.text.toString()
                if (currentText.isNotEmpty()) {
                    tvInputName.setText(currentText.dropLast(1))
                }
            }
        } else {
            commitChar()
            lastTappedChar = char
            tapCount = 0
        }
        
        lastCharAdded = chars[tapCount]
        if (currentNavState == NavigationState.CREATING_CONTACT || currentNavState == NavigationState.UPDATING_CONTACT) {
            tvInputName.append(lastCharAdded)
        } else {
            tvSearchBar.setText(currentSearchQuery + lastCharAdded)
        }
        handler.postDelayed(multiTapRunnable, MULTI_TAP_TIMEOUT)
    }

    private fun commitChar() {
        if (lastTappedChar != '\u0000') {
            val textToSpeak = if (lastCharAdded == " ") "space" else lastCharAdded
            speak(textToSpeak)
            
            if (currentNavState != NavigationState.CREATING_CONTACT && currentNavState != NavigationState.UPDATING_CONTACT) {
                currentSearchQuery += lastCharAdded
                updateSearchUI()
                announceSearchCount()
            }
            
            lastTappedChar = '\u0000'
            tapCount = 0
            lastCharAdded = ""
        }
    }

    private fun announceSearchCount() {
        if (currentNavState == NavigationState.CONTACTS_LIST && currentSearchQuery.isNotEmpty()) {
            val count = getContactMatchCount(currentSearchQuery)
            speak("found $count results", queueMode = TextToSpeech.QUEUE_ADD)
        }
    }

    private fun updateSearchUI() {
        tvSearchBar.setText(if (currentSearchQuery.isEmpty()) "" else currentSearchQuery)
        contactsAdapter.filter(currentSearchQuery)
        currentContactIndex = -1 // Reset selection on filter
    }

    private fun showCreateContact() {
        Log.d(TAG, "showCreateContact called")
        dialerLayout.visibility = View.GONE
        createContactContainer.visibility = View.VISIBLE
        formKeypadGrid.visibility = View.GONE
        recentContainer.visibility = View.GONE
        contactsContainer.visibility = View.GONE
        inCallContainer.visibility = View.GONE
        
        tvContactTitle.text = "Creating new contact"
        isUpdatingExistingContact = false

        tvInputNumber.setText(tvDisplay.text)
        tvInputName.setText("")
        isNameFieldFocused = true
        currentNavState = NavigationState.CREATING_CONTACT
        speak("creating new contact, enter name")
    }

    private fun showInCall(name: String, number: String) {
        captureStateBeforeCall()
        isCallUIReady = false
        lastKnownRoute = -1

        dialerLayout.visibility = View.GONE
        createContactContainer.visibility = View.GONE
        recentContainer.visibility = View.GONE
        contactsContainer.visibility = View.GONE
        incomingCallContainer.visibility = View.GONE
        simSelectionContainer.visibility = View.GONE
        inCallKeypadContainer.visibility = View.GONE
        inCallContainer.visibility = View.VISIBLE
        
        tvInCallName.text = name
        tvInCallNumber.text = number
        tvCallStatus.text = "In Call"
        
        currentNavState = NavigationState.IN_CALL
        speak("Call active with $name")
        
        setupInCallButtons()
        isCallUIReady = true
    }

    private fun setupInCallButtons() {
        btnMute.setOnClickListener { toggleMute() }
        btnSpeaker.setOnClickListener { toggleSpeaker() }
        btnHold.setOnClickListener { toggleHold() }
        btnInCallKeypad.setOnClickListener { showInCallKeypad() }
        btnDisconnect.setOnClickListener { endCall() }

        // Sync initial state if available - do it silently
        CallManager.currentAudioState?.let { 
            android.util.Log.d("AudioCheck", "Syncing initial AudioState: route=${it.route}")
            updateAudioRouteUI(it, shouldSpeak = false) 
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            CallManager.currentEndpoint?.let {
                android.util.Log.d("AudioCheck", "Syncing initial CallEndpoint: type=${it.endpointType}")
                updateCallEndpointUI(it, shouldSpeak = false)
            }
        }
    }

    private fun setupGlobalCallListener() {
        CallManager.onCallChanged = {
            runOnUiThread {
                val call = CallManager.currentCall
                if (call == null) {
                    if (currentNavState == NavigationState.IN_CALL || currentNavState == NavigationState.INCOMING_CALL) {
                        speak("call ended")
                        restoreStateAfterCall()
                    }
                } else {
                    handleCallState(call)
                }
            }
        }

        CallManager.onAudioStateChanged = { audioState ->
            android.util.Log.d("AudioCheck", "onAudioStateChanged: route=${audioState.route}")
            runOnUiThread {
                updateAudioRouteUI(audioState)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            CallManager.onEndpointChanged = { endpoint ->
                android.util.Log.d("AudioCheck", "onEndpointChanged: type=${endpoint.endpointType}")
                runOnUiThread {
                    updateCallEndpointUI(endpoint)
                }
            }
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun updateCallEndpointUI(endpoint: CallEndpoint, shouldSpeak: Boolean = true) {
        val route = endpoint.endpointType
        android.util.Log.d("AudioCheck", "updateCallEndpointUI: type=$route, shouldSpeak=$shouldSpeak, isReady=$isCallUIReady")
        val routeChanged = route != lastKnownRoute
        lastKnownRoute = route

        val routeName = when (route) {
            CallEndpoint.TYPE_EARPIECE -> "earpiece"
            CallEndpoint.TYPE_SPEAKER -> "speaker"
            CallEndpoint.TYPE_BLUETOOTH -> "bluetooth"
            CallEndpoint.TYPE_WIRED_HEADSET -> "headset"
            else -> "unknown"
        }
        
        if (shouldSpeak && isCallUIReady && routeChanged) {
            android.util.Log.d("AudioCheck", "Speaking: audio routed to $routeName")
            speak("audio routed to $routeName")
        }
        
        // Highlight speaker button if active
        btnSpeaker.setBackgroundResource(if (route == CallEndpoint.TYPE_SPEAKER) R.drawable.bg_pill_white else R.drawable.bg_pill_gray)
    }

    private fun updateAudioRouteUI(audioState: CallAudioState, shouldSpeak: Boolean = true) {
        val route = audioState.route
        android.util.Log.d("AudioCheck", "updateAudioRouteUI: route=$route, shouldSpeak=$shouldSpeak, isReady=$isCallUIReady")
        val routeChanged = route != lastKnownRoute
        lastKnownRoute = route

        val routeName = when (route) {
            CallAudioState.ROUTE_EARPIECE -> "earpiece"
            CallAudioState.ROUTE_SPEAKER -> "speaker"
            CallAudioState.ROUTE_BLUETOOTH -> "bluetooth"
            CallAudioState.ROUTE_WIRED_HEADSET -> "headset"
            else -> "unknown"
        }
        
        if (shouldSpeak && isCallUIReady && routeChanged) {
            android.util.Log.d("AudioCheck", "Speaking: audio routed to $routeName")
            speak("audio routed to $routeName")
        }
        
        // Highlight speaker button if active
        btnSpeaker.setBackgroundResource(if (route == CallAudioState.ROUTE_SPEAKER) R.drawable.bg_pill_white else R.drawable.bg_pill_gray)
    }

    private fun captureStateBeforeCall() {
        if (previousNavStateBeforeIncoming != null) return
        if (currentNavState == NavigationState.IN_CALL || currentNavState == NavigationState.INCOMING_CALL) return

        previousNavStateBeforeIncoming = currentNavState
        
        // Save current visibilities
        previousVisibilities = mapOf(
            dialerLayout to dialerLayout.visibility,
            contactsContainer to contactsContainer.visibility,
            recentContainer to recentContainer.visibility,
            createContactContainer to createContactContainer.visibility,
            inCallContainer to inCallContainer.visibility
        )

        // Determine if we should go back to home screen/previous app
        if (!wasLaunchedForCall) {
            wasLaunchedForCall = !isResumed
        }
    }

    private fun restoreStateAfterCall() {
        stopCallTimer()
        callStartTime = 0
        inCallContainer.visibility = View.GONE
        incomingCallContainer.visibility = View.GONE
        simSelectionContainer.visibility = View.GONE
        inCallKeypadContainer.visibility = View.GONE

        tvDisplay.text = ""
        updateContactMatches()

        val shouldMinimize = wasLaunchedForCall
        wasLaunchedForCall = false // Reset immediately

        currentNavState = previousNavStateBeforeIncoming ?: NavigationState.DIALER
        if (previousVisibilities.isNotEmpty()) {
            previousVisibilities.forEach { (view, visibility) ->
                view.visibility = visibility
            }
        } else {
            dialerLayout.visibility = View.VISIBLE
            contactsContainer.visibility = View.GONE
            recentContainer.visibility = View.GONE
            createContactContainer.visibility = View.GONE
            inCallContainer.visibility = View.GONE
            simSelectionContainer.visibility = View.GONE
            inCallKeypadContainer.visibility = View.GONE
        }

        if (shouldMinimize) {
            moveTaskToBack(true)
        } else {
            if (currentNavState == NavigationState.DIALER) {
                speakHome()
            }
        }
        
        // Reset tracking variables
        previousNavStateBeforeIncoming = null
        previousVisibilities = emptyMap()
    }

    private fun updateCallUI(call: Call) {
        val state = call.state
        tvCallStatus.text = when (state) {
            Call.STATE_RINGING -> "Incoming Call..."
            Call.STATE_DIALING -> "Dialing..."
            Call.STATE_CONNECTING -> "Connecting..."
            Call.STATE_ACTIVE -> "In Call"
            Call.STATE_HOLDING -> "On Hold"
            Call.STATE_DISCONNECTED -> "Disconnected"
            else -> "Call Active"
        }

        if (state == Call.STATE_ACTIVE) {
            startCallTimer()
        } else {
            stopCallTimer()
        }
    }

    private fun startCallTimer() {
        if (timerRunnable != null) return

        if (callStartTime == 0L) {
            callStartTime = System.currentTimeMillis()
        }

        tvCallTimer.visibility = View.VISIBLE
        timerRunnable = object : Runnable {
            override fun run() {
                val duration = System.currentTimeMillis() - callStartTime
                val seconds = (duration / 1000) % 60
                val minutes = (duration / (1000 * 60)) % 60
                val hours = (duration / (1000 * 60 * 60))

                val timeStr = if (hours > 0) {
                    String.format("%02d:%02d:%02d", hours, minutes, seconds)
                } else {
                    String.format("%02d:%02d", minutes, seconds)
                }
                tvCallTimer.text = timeStr
                handler.postDelayed(this, 1000)
            }
        }
        handler.post(timerRunnable!!)
    }

    private fun stopCallTimer() {
        timerRunnable?.let { handler.removeCallbacks(it) }
        timerRunnable = null
        tvCallTimer.visibility = View.GONE
    }

    private var isMuted = false
    private var isSpeakerOn = false
    private var isHeld = false

    private fun toggleMute() {
        isMuted = !isMuted
        CallManager.mute(isMuted)
        btnMute.setBackgroundResource(if (isMuted) R.drawable.bg_pill_white else R.drawable.bg_pill_gray)
        speak(if (isMuted) "muted" else "unmuted")
    }

    private fun toggleSpeaker() {
        isSpeakerOn = !isSpeakerOn
        CallManager.speaker(isSpeakerOn)
        btnSpeaker.setBackgroundResource(if (isSpeakerOn) R.drawable.bg_pill_white else R.drawable.bg_pill_gray)
        speak(if (isSpeakerOn) "speaker on" else "speaker off")
    }

    private fun toggleHold() {
        isHeld = !isHeld
        CallManager.hold(isHeld)
        btnHold.setBackgroundResource(if (isHeld) R.drawable.bg_pill_white else R.drawable.bg_pill_gray)
        tvCallStatus.text = if (isHeld) "On Hold" else "In Call"
        speak(if (isHeld) "call on hold" else "call resumed")
    }

    private fun showInCallKeypad() {
        speak("keypad opened")
        inCallContainer.visibility = View.GONE
        inCallKeypadContainer.visibility = View.VISIBLE
        currentNavState = NavigationState.IN_CALL_KEYPAD
        tvDtmfDigits.text = ""
    }

    private fun hideInCallKeypad() {
        inCallKeypadContainer.visibility = View.GONE
        inCallContainer.visibility = View.VISIBLE
        currentNavState = NavigationState.IN_CALL
        speak("returned to call screen")
    }

    private fun endCall() {
        speak("call ended")
        updateLockScreenVisibility(false)
        CallManager.disconnect()
        restoreStateAfterCall()

        // Refresh recent calls after a short delay to allow system call log to update
        handler.postDelayed({
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED) {
                fetchRecentCalls(limit = 10)
            }
        }, 1000L)
    }

    private fun showIncomingCall(name: String, number: String) {
        captureStateBeforeCall()
        
        // Hide all main containers
        dialerLayout.visibility = View.GONE
        contactsContainer.visibility = View.GONE
        recentContainer.visibility = View.GONE
        createContactContainer.visibility = View.GONE
        inCallContainer.visibility = View.GONE
        simSelectionContainer.visibility = View.GONE
        inCallKeypadContainer.visibility = View.GONE
        
        // Show incoming call container
        incomingCallContainer.visibility = View.VISIBLE
        currentNavState = NavigationState.INCOMING_CALL
        
        tvIncomingName.text = name
        tvIncomingNumber.text = number
        
        val message = "incoming call $name $number, press 1 to answer, 2 to end call, 3 to hide call"
        
        // Setup repeating announcement
        repeatingSpeakRunnable?.let { handler.removeCallbacks(it) }
        repeatingSpeakRunnable = object : Runnable {
            override fun run() {
                if (currentNavState == NavigationState.INCOMING_CALL) {
                    speak(message)
                    handler.postDelayed(this, INCOMING_CALL_INTERVAL)
                }
            }
        }
        handler.post(repeatingSpeakRunnable!!)
        
        btnAnswer.setOnClickListener { answerCall() }
        btnIgnore.setOnClickListener { ignoreCall() }
        btnHide.setOnClickListener { hideIncomingCall(false) }
    }

    private fun handleIncomingCallInput(keyCode: Int) {
        when (keyCode) {
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> answerCall()
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> ignoreCall()
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> hideIncomingCall(false)
        }
    }

    private fun answerCall() {
        repeatingSpeakRunnable?.let { handler.removeCallbacks(it) }
        CallManager.answer()
        val name = tvIncomingName.text.toString()
        val number = tvIncomingNumber.text.toString()
        incomingCallContainer.visibility = View.GONE
        showInCall(name, number)
    }

    private fun ignoreCall() {
        repeatingSpeakRunnable?.let { handler.removeCallbacks(it) }
        CallManager.disconnect()
        speak("call ignored")
        hideIncomingCall(true)

        // Refresh recent calls after a short delay to allow system call log to update
        handler.postDelayed({
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED) {
                fetchRecentCalls(limit = 10)
            }
        }, 1000L)
    }

    private fun hideIncomingCall(isIgnored: Boolean) {
        repeatingSpeakRunnable?.let { handler.removeCallbacks(it) }
        tts?.stop()
        
        if (isIgnored) {
            // If ignored, we return to dialer or background
            if (wasLaunchedForCall) {
                incomingCallContainer.visibility = View.GONE
                moveTaskToBack(true)
                wasLaunchedForCall = false
            } else {
                incomingCallContainer.visibility = View.GONE
                dialerLayout.visibility = View.VISIBLE
                currentNavState = NavigationState.DIALER
            }
        } else {
            // "Hide" action: return to previous screen
            restoreStateAfterCall()
        }
    }

    private fun hideCreateContact() {
        createContactContainer.visibility = View.GONE
        dialerLayout.visibility = View.VISIBLE
        currentNavState = NavigationState.DIALER
        tvDisplay.text = ""
        lastTappedChar = '\u0000'
        handler.removeCallbacks(multiTapRunnable)
        updateContactMatches()
        speakHome(TextToSpeech.QUEUE_ADD)
    }

    private fun getGoogleAccountName(): String? {
        return try {
            val accountManager = AccountManager.get(this)
            val accounts = accountManager.getAccountsByType("com.google")
            if (accounts.isNotEmpty()) accounts[0].name else null
        } catch (e: Exception) {
            Log.e(TAG, "Error in getContactNameFromNumber", e)
            null
        }
    }

    private fun saveContact() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.WRITE_CONTACTS), WRITE_CONTACTS_PERMISSION_REQUEST_CODE)
            return
        }

        val name = tvInputName.text.toString().trim()
        val number = tvInputNumber.text.toString().trim()

        if (isUpdatingExistingContact) {
             val contact = contactsAdapter.getContactAt(currentContactIndex)
             if (contact != null) {
                 updateContact(contact, name, number)
                 return
             }
        }

        if (name.isEmpty()) {
            speak("name cannot be empty")
            currentNavState = NavigationState.CREATING_CONTACT
            return
        }

        val googleEmail = getGoogleAccountName()
        val ops = arrayListOf<android.content.ContentProviderOperation>()
        ops.add(android.content.ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, if (googleEmail != null) "com.google" else null)
            .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, googleEmail)
            .build())

        ops.add(android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
            .build())

        ops.add(android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.Data.DATA1, number)
            .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
            .build())

        try {
            contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            speak("contact saved")
            hideCreateContact()
            fetchContacts() // Refresh internal list
        } catch (e: Exception) {
            android.util.Log.e("PhoneDialer", "Failed to save contact", e)
            speak("failed to save contact")
        }
    }

    private fun updateContactSelection() {
        if (currentContactIndex != -1) {
            contactsAdapter.setSelectedPosition(currentContactIndex)
            rvContacts.scrollToPosition(currentContactIndex)
            val contact = contactsAdapter.getContactAt(currentContactIndex)
            contact?.let {
                if (currentNavState == NavigationState.SOS_CONTACT_SELECT) {
                    speak("${it.name} ${it.phoneNumber}, say confirm to add it as emergency number")
                } else {
                    speak("${it.name}, ${it.phoneNumber}")
                }
            }
        }
    }

    private fun showContacts(shouldSpeak: Boolean = false, preserveSOS: Boolean = false) {
        Log.d(TAG, "showContacts called, shouldSpeak=$shouldSpeak, preserveSOS=$preserveSOS")
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_CONTACTS), CONTACTS_PERMISSION_REQUEST_CODE)
        } else {
            if (shouldSpeak) {
                speak("opened contacts list", queueMode = TextToSpeech.QUEUE_ADD)
            }
            dialerLayout.visibility = View.GONE
            recentContainer.visibility = View.GONE
            createContactContainer.visibility = View.GONE
            contactsContainer.visibility = View.VISIBLE
            
            if (!preserveSOS) {
                currentNavState = NavigationState.CONTACTS_LIST
            }

            currentSearchQuery = ""
            isContactSearchModeNumbers = false
            updateSearchUI()
            
            if (!hasLoadedFullContacts) {
                fetchContacts() // Load full contacts
            }
        }
    }

    private fun hideContacts() {
        contactsContainer.visibility = View.GONE
        dialerLayout.visibility = View.VISIBLE
        currentNavState = NavigationState.DIALER
        currentContactIndex = -1
        contactsAdapter.setSelectedPosition(-1)
        currentSearchQuery = ""
        lastTappedChar = '\u0000'
        handler.removeCallbacks(multiTapRunnable)
        speakHome()
    }

    private fun fetchContacts(limit: Int? = null, sequentially: Boolean = false) {
        Log.d(TAG, "fetchContacts: limit=$limit, sequentially=$sequentially")
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "Missing READ_CONTACTS permission for fetchContacts")
            return
        }

        clearSequentialRunnables()

        Thread {
            try {
                val contactsMap = LinkedHashMap<String, Contact>()
                val cursor = contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                        ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI
                    ),
                    null,
                    null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY + " ASC"
                )

                cursor?.use {
                    val idIndex = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                    val nameIndex = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY)
                    val numberIndex = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val photoIndex = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)

                    if (idIndex != -1 && nameIndex != -1 && numberIndex != -1) {
                        var count = 0
                        while (it.moveToNext() && (limit == null || count < limit)) {
                            val id = it.getString(idIndex) ?: ""
                            val name = it.getString(nameIndex) ?: "Unknown"
                            val number = it.getString(numberIndex) ?: ""
                            val photoUri = if (photoIndex != -1) it.getString(photoIndex) else null
                            
                            // Normalize number for comparison
                            val normalized = number.replace(Regex("[^0-9+]"), "")
                            val key = "$name|$normalized"

                            if (!contactsMap.containsKey(key)) {
                                contactsMap[key] = Contact(id, name, number, photoUri)
                                count++
                            }
                        }
                    }
                }

                val contactsList = contactsMap.values.toList()

                runOnUiThread {
                    if (sequentially && limit != null) {
                        val sequentialList = mutableListOf<Contact>()
                        contactsList.forEachIndexed { index, contact ->
                            val runnable = Runnable {
                                sequentialList.add(contact)
                                allContacts = sequentialList.toList()
                                contactsAdapter.updateContacts(allContacts)
                                updateContactMatches()
                            }
                            sequentialRunnables.add(runnable)
                            handler.postDelayed(runnable, index * 200L)
                        }
                    } else {
                        allContacts = contactsList
                        contactsAdapter.updateContacts(contactsList)
                        updateContactMatches()
                    }

                    if (limit == null) {
                        hasLoadedFullContacts = true
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("PhoneDialer", "Error fetching contacts", e)
            }
        }.start()
    }

    private fun fetchPhoneNumberForContact(contact: Contact, callback: (String) -> Unit) {
        Thread {
            var phoneNumber: String? = null
            val cursor = contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID + " = ?",
                arrayOf(contact.id),
                null
            )

            cursor?.use {
                if (it.moveToFirst()) {
                    val index = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    if (index != -1) {
                        phoneNumber = it.getString(index)
                    }
                }
            }

            val finalNumber = phoneNumber ?: ""
            contact.phoneNumber = finalNumber
            callback(finalNumber)
        }.start()
    }

    private val CONTACTS_PERMISSION_REQUEST_CODE = 456
    private val WRITE_CONTACTS_PERMISSION_REQUEST_CODE = 147

    private fun checkDefaultDialer() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(Context.ROLE_SERVICE) as RoleManager
            if (!roleManager.isRoleHeld(RoleManager.ROLE_DIALER)) {
                val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_DIALER)
                startActivityForResult(intent, REQUEST_DEFAULT_DIALER)
            }
        } else {
            val telecomManager = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            if (telecomManager.defaultDialerPackage != packageName) {
                val intent = Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER)
                    .putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, packageName)
                startActivityForResult(intent, REQUEST_DEFAULT_DIALER)
            }
        }
    }

    private fun setupRecentList() {
        recentAdapter = ContactsAdapter(
            emptyList(),
            onContactFetchRequest = { contact, position ->
                if (contact.name == "Loading..." || contact.phoneNumber == null) {
                    fetchDetailsForRecentCall(contact) {
                        runOnUiThread {
                            recentAdapter.notifyItemChanged(position)
                        }
                    }
                }
            },
            onContactClick = { contact ->
                if (contact.phoneNumber == null || contact.name == "Loading...") {
                    fetchDetailsForRecentCall(contact) { number ->
                        runOnUiThread {
                            tvDisplay.text = number
                            hideRecent()
                            speak("Selected ${contact.name}")
                        }
                    }
                } else {
                    tvDisplay.text = contact.phoneNumber
                    hideRecent()
                    speak("Selected ${contact.name}")
                }
            },
            onUpdateClick = { /* Not used in recents */ },
            onDeleteClick = { contact ->
                currentRecentIndex = fullRecentList.indexOf(contact)
                currentNavState = NavigationState.RECENT_DELETE_CONFIRM
                speak("press enter to delete current call log, backspace to cancel")
            },
            showUpdate = false
        )
        rvRecent.layoutManager = LinearLayoutManager(this)
        rvRecent.adapter = recentAdapter
        
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED) {
            fetchRecentCalls(limit = 10)
        }
    }

    private fun handleRecentNavigation(keyCode: Int, unicodeChar: Char) {
        val totalRecent = recentAdapter.itemCount

        if (keyCode == KeyEvent.KEYCODE_STAR || keyCode == KeyEvent.KEYCODE_NUMPAD_MULTIPLY || unicodeChar == '*') {
            if (currentRecentIndex != -1) {
                currentNavState = NavigationState.RECENT_DELETE_CONFIRM
                speak("press enter to delete current call log, backspace to cancel, or star to save")
            }
            return
        }

        when (keyCode) {
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_NUMPAD_ADD -> {
                if (totalRecent == 0) return
                if (currentRecentIndex == -1) {
                    currentRecentIndex = 0
                } else {
                    currentRecentIndex = (currentRecentIndex + 1) % totalRecent
                }
                
                // If user scrolls through first 5 logs (index 4 is the 5th log)
                if (currentRecentIndex >= 4 && !hasStartedLoadingFullRecent) {
                    hasStartedLoadingFullRecent = true
                    loadNextRecentItemSequentially()
                }
                
                updateRecentSelection()
            }
            KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> {
                if (totalRecent == 0) return
                if (currentRecentIndex == -1) {
                    currentRecentIndex = totalRecent - 1
                } else {
                    currentRecentIndex = (currentRecentIndex - 1 + totalRecent) % totalRecent
                }
                updateRecentSelection()
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                val currentTime = System.currentTimeMillis()
                if (currentTime - lastEnterPressTime < MULTI_PRESS_INTERVAL) {
                    enterPressCount++
                } else {
                    enterPressCount = 1
                }
                lastEnterPressTime = currentTime

                enterPressRunnable?.let { handler.removeCallbacks(it) }

                if (enterPressCount >= 3) {
                    enterPressCount = 0
                    speak("quitting phone dialer app", EXIT_UTTERANCE_ID)
                } else {
                    if (currentRecentIndex != -1) {
                        enterPressRunnable = Runnable {
                            enterPressCount = 0
                            val contact = recentAdapter.getContactAt(currentRecentIndex)
                            contact?.let {
                                performCall(it.phoneNumber)
                            }
                        }
                        handler.postDelayed(enterPressRunnable!!, MULTI_PRESS_INTERVAL)
                    }
                }
            }
            KeyEvent.KEYCODE_DEL -> {
                hideRecent()
            }
        }
    }

    private fun updateRecentSelection() {
        if (currentRecentIndex != -1) {
            recentAdapter.setSelectedPosition(currentRecentIndex)
            rvRecent.scrollToPosition(currentRecentIndex)
            val contact = recentAdapter.getContactAt(currentRecentIndex)
            contact?.let {
                // Speak name and number (digits will be separated by default)
                speak("${it.name}, ${it.phoneNumber}")
                
                // Speak call details (type, date, time) naturally
                if (it.callType != null) {
                    val details = "${it.callType}, ${it.callDate}, ${it.callTime}"
                    speak(details, isNaturalText = true, queueMode = TextToSpeech.QUEUE_ADD)
                }
            }
        }
    }

    private fun loadNextRecentItemSequentially() {
        if (currentLoadedRecentCount < fullRecentList.size) {
            handler.postDelayed({
                currentLoadedRecentCount++
                recentAdapter.updateContacts(fullRecentList.take(currentLoadedRecentCount))
                
                if (currentLoadedRecentCount < fullRecentList.size) {
                    loadNextRecentItemSequentially()
                } else {
                    hasLoadedFullRecent = true
                }
            }, 300L) // 300ms interval for "one by one" effect
        } else {
            hasLoadedFullRecent = true
        }
    }

    private fun showRecent(shouldSpeak: Boolean = false) {
        Log.d(TAG, "showRecent called, shouldSpeak=$shouldSpeak")
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_CALL_LOG), RECENT_PERMISSION_REQUEST_CODE)
        } else {
            if (shouldSpeak) {
                speak("opened call history")
            }
            dialerLayout.visibility = View.GONE
            contactsContainer.visibility = View.GONE
            recentContainer.visibility = View.VISIBLE
            currentNavState = NavigationState.RECENT_LIST
            // fetchRecentCalls(10) already called in setupRecentList
        }
    }

    private fun hideRecent() {
        recentContainer.visibility = View.GONE
        dialerLayout.visibility = View.VISIBLE
        currentNavState = NavigationState.DIALER
        currentRecentIndex = -1
        recentAdapter.setSelectedPosition(-1)
        speakHome()
    }

    private fun fetchRecentCalls(limit: Int? = null) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            return
        }

        Thread {
            try {
                val recentList = mutableListOf<Contact>()
                val seenNumbers = mutableSetOf<String>()
                val cursor = contentResolver.query(
                    CallLog.Calls.CONTENT_URI,
                    arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE),
                    null,
                    null,
                    CallLog.Calls.DATE + " DESC"
                )

                val fullList = mutableListOf<Contact>()
                val dateFormatter = java.text.SimpleDateFormat("dd MMM yyyy", java.util.Locale.getDefault())
                val timeFormatter = java.text.SimpleDateFormat("hh:mm a", java.util.Locale.getDefault())

                cursor?.use {
                    val idIndex = it.getColumnIndex(CallLog.Calls._ID)
                    val numberIndex = it.getColumnIndex(CallLog.Calls.NUMBER)
                    val nameIndex = it.getColumnIndex(CallLog.Calls.CACHED_NAME)
                    val typeIndex = it.getColumnIndex(CallLog.Calls.TYPE)
                    val dateIndex = it.getColumnIndex(CallLog.Calls.DATE)

                    if (idIndex != -1 && numberIndex != -1) {
                        var count = 0
                        while (it.moveToNext()) {
                            val id = it.getString(idIndex) ?: ""
                            val number = it.getString(numberIndex) ?: ""
                            val cachedName = if (nameIndex != -1) it.getString(nameIndex) else null
                            val callTypeInt = if (typeIndex != -1) it.getInt(typeIndex) else -1
                            val dateLong = if (dateIndex != -1) it.getLong(dateIndex) else 0L
                            
                            val normalizedNumber = number.replace(Regex("[^0-9+]"), "")
                            
                            if (number.isNotEmpty() && !seenNumbers.contains(normalizedNumber)) {
                                // Fetch real name from contacts database immediately
                                var resolvedName: String? = null
                                if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                                    val contactUri = Uri.withAppendedPath(
                                        ContactsContract.PhoneLookup.CONTENT_FILTER_URI, 
                                        Uri.encode(number)
                                    )
                                    val contactCursor = contentResolver.query(
                                        contactUri,
                                        arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                                        null,
                                        null,
                                        null
                                    )
                                    contactCursor?.use { cCursor ->
                                        if (cCursor.moveToFirst()) {
                                            val nIdx = cCursor.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME)
                                            if (nIdx != -1) {
                                                resolvedName = cCursor.getString(nIdx)
                                            }
                                        }
                                    }
                                }

                                val initialName = resolvedName ?: cachedName ?: number
                                
                                val typeStr = when (callTypeInt) {
                                    CallLog.Calls.INCOMING_TYPE -> "incoming"
                                    CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                                    CallLog.Calls.MISSED_TYPE -> "missed"
                                    else -> "call"
                                }
                                
                                val callDate = dateFormatter.format(java.util.Date(dateLong))
                                val callTime = timeFormatter.format(java.util.Date(dateLong))

                                val contact = Contact(id, initialName, number, null, typeStr, callDate, callTime)
                                
                                if (limit == null || count < limit) {
                                    recentList.add(contact)
                                }
                                fullList.add(contact)
                                seenNumbers.add(normalizedNumber)
                                count++
                            }
                        }
                    }
                }

                runOnUiThread {
                    fullRecentList = fullList
                    recentAdapter.updateContacts(recentList)
                    currentLoadedRecentCount = recentList.size
                    if (limit == null) {
                        hasLoadedFullRecent = true
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("PhoneDialer", "Error fetching recent calls", e)
            }
        }.start()
    }

    private fun handleRecentDeleteConfirm(keyCode: Int, unicodeChar: Char) {
        val contact = recentAdapter.getContactAt(currentRecentIndex) ?: return
        when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                deleteCallLog(contact)
            }
            KeyEvent.KEYCODE_DEL -> {
                hideRecent()
                speak("cancelled, back to dialer")
            }
            KeyEvent.KEYCODE_STAR, KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> {
                if (!isNumberInContacts(contact.phoneNumber)) {
                    currentNavState = NavigationState.RECENT_SAVE_CONFIRM
                    speak("press enter to save current number, backspace to cancel")
                } else {
                    speak("number already in contacts")
                }
            }
            else -> {
                if (unicodeChar == '*') {
                    if (!isNumberInContacts(contact.phoneNumber)) {
                        currentNavState = NavigationState.RECENT_SAVE_CONFIRM
                        speak("press enter to save current number, backspace to cancel")
                    } else {
                        speak("number already in contacts")
                    }
                }
            }
        }
    }

    private fun handleRecentSaveConfirm(keyCode: Int) {
        val contact = recentAdapter.getContactAt(currentRecentIndex) ?: return
        when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                saveNumberToContacts(contact)
            }
            KeyEvent.KEYCODE_DEL -> {
                currentNavState = NavigationState.RECENT_DELETE_CONFIRM
                speak("cancelled save, press enter to delete current call log, or star to save")
            }
        }
    }

    private fun isNumberInContacts(phoneNumber: String?): Boolean {
        if (phoneNumber.isNullOrEmpty()) return false
        val uri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(phoneNumber)
        )
        val cursor = contentResolver.query(
            uri,
            arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
            null,
            null,
            null
        )
        cursor?.use {
            if (it.moveToFirst()) return true
        }
        return false
    }

    private fun deleteCallLog(contact: Contact) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.WRITE_CALL_LOG), WRITE_CALL_LOG_PERMISSION_REQUEST_CODE)
            return
        }

        Thread {
            try {
                val uri = CallLog.Calls.CONTENT_URI
                val number = contact.phoneNumber
                
                val deleted = if (number.isNullOrEmpty()) {
                    // Fallback to ID if number is not resolved yet
                    contentResolver.delete(uri, CallLog.Calls._ID + " = ?", arrayOf(contact.id))
                } else {
                    // Delete all entries for this number since the UI groups them
                    contentResolver.delete(uri, CallLog.Calls.NUMBER + " = ?", arrayOf(number))
                }

                if (deleted > 0) {
                    runOnUiThread {
                        speak("call log deleted")
                        currentRecentIndex = -1
                        currentNavState = NavigationState.RECENT_LIST
                        fetchRecentCalls() // Refresh
                    }
                } else {
                    runOnUiThread {
                        speak("failed to delete call log")
                        currentNavState = NavigationState.RECENT_LIST
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("PhoneDialer", " deleting call log", e)
                runOnUiThread {
                    speak("error deleting call log")
                    currentNavState = NavigationState.DIALER
                }
            }
        }.start()
    }

    private fun saveNumberToContacts(contact: Contact) {
        tvDisplay.text = contact.phoneNumber ?: ""
        showCreateContact()
        // Override the default showCreateContact behavior if needed
        tvInputName.setText("")
        currentNavState = NavigationState.CREATING_CONTACT
    }

    private fun fetchDetailsForRecentCall(contact: Contact, callback: (String) -> Unit) {
        Thread {
            var number: String? = contact.phoneNumber
            
            // If number is missing, get it from the call log entry
            if (number == null) {
                val callCursor = contentResolver.query(
                    CallLog.Calls.CONTENT_URI,
                    arrayOf(CallLog.Calls.NUMBER),
                    CallLog.Calls._ID + " = ?",
                    arrayOf(contact.id),
                    null
                )

                callCursor?.use {
                    if (it.moveToFirst()) {
                        val numIdx = it.getColumnIndex(CallLog.Calls.NUMBER)
                        number = it.getString(numIdx)
                    }
                }
            }

            // Strict resolution: Always check contacts database
            var resolvedName: String? = null
            if (!number.isNullOrEmpty()) {
                val contactUri = Uri.withAppendedPath(
                    ContactsContract.PhoneLookup.CONTENT_FILTER_URI, 
                    Uri.encode(number)
                )
                val contactCursor = contentResolver.query(
                    contactUri,
                    arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                    null,
                    null,
                    null
                )
                contactCursor?.use {
                    if (it.moveToFirst()) {
                        val nameIdx = it.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME)
                        resolvedName = it.getString(nameIdx)
                    }
                }
            }

            val finalNumber = number ?: ""
            // If contact was deleted (resolvedName is null), use number as name
            val finalName = resolvedName ?: finalNumber
            
            contact.name = finalName
            contact.phoneNumber = finalNumber
            
            runOnUiThread {
                callback(finalNumber)
            }
        }.start()
    }

    private val RECENT_PERMISSION_REQUEST_CODE = 789

    private fun setupActionButtons() {
        val backspace = findViewById<View>(R.id.btnBackspace)
        backspace.isFocusable = false
        backspace.isFocusableInTouchMode = false
        backspace.setOnClickListener {
            deleteLastCharacter()
        }

        val call = findViewById<View>(R.id.btnCall)
        call.isFocusable = false
        call.isFocusableInTouchMode = false
        call.setOnClickListener {
            performCall()
        }

        val contacts = findViewById<View>(R.id.btnContacts)
        contacts.isFocusable = false
        contacts.isFocusableInTouchMode = false
        contacts.setOnClickListener {
            showContacts()
        }

        val recent = findViewById<View>(R.id.btnRecent)
        recent.isFocusable = false
        recent.isFocusableInTouchMode = false
        recent.setOnClickListener {
            showRecent()
        }

        btnSaveContact.setOnClickListener {
            saveContact()
        }
    }

    private fun setupTouchListeners() {
        tvMatch1.setOnClickListener {
            val text = tvMatch1.text.toString()
            if (text.isNotEmpty()) {
                val number = text.substringAfter(": ").trim()
                performCall(number)
            }
        }
        tvMatch2.setOnClickListener {
            val text = tvMatch2.text.toString()
            if (text.isNotEmpty()) {
                val number = text.substringAfter(": ").trim()
                performCall(number)
            }
        }

        tvSearchBar.setOnClickListener {
            showKeyboard(tvSearchBar)
        }
        tvInputName.setOnClickListener {
            isNameFieldFocused = true
            showKeyboard(tvInputName)
        }
        tvInputNumber.setOnClickListener {
            isNameFieldFocused = false
            showKeyboard(tvInputNumber)
        }
    }

    private fun showKeyboard(view: View) {
        if (view == tvInputNumber) {
            formKeypadGrid.visibility = View.VISIBLE
            // Hide system keyboard if showing
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(view.windowToken, 0)
        } else {
            formKeypadGrid.visibility = View.GONE
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(view, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun performCall(numberOverride: String? = null, simSlot: Int? = null) {
        val number = numberOverride ?: tvDisplay.text.toString()
        if (number.isNotEmpty()) {
            captureStateBeforeCall()

            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, 
                    arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE), 
                    CALL_PERMISSION_REQUEST_CODE)
                return
            }

            val name = getContactNameFromNumber(number) ?: number
            
            pendingCallNumber = number
            pendingCallName = name

            val telecomManager = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            availableSimAccounts = try {
                telecomManager.callCapablePhoneAccounts
            } catch (e: SecurityException) {
                emptyList()
            }

            if (simSlot != null && simSlot > 0 && simSlot <= availableSimAccounts.size) {
                selectedSimAccount = availableSimAccounts[simSlot - 1]
                val carriers = getCarrierNames(this)
                val label = if (simSlot == 1) carriers.first else carriers.second
                speak("Calling $name on $label", CALL_UTTERANCE_ID)
            } else if (availableSimAccounts.size > 1) {
                currentNavState = NavigationState.SIM_SELECTION
                showSimSelectionUI()
                val carriers = getCarrierNames(this)
                speak("Select SIM: Press 1 for ${carriers.first}. Press 2 for ${carriers.second}.")
            } else {
                selectedSimAccount = availableSimAccounts.firstOrNull()
                speak("Calling $name", CALL_UTTERANCE_ID)
            }
        } else {
            Toast.makeText(this, "Please enter a number", Toast.LENGTH_SHORT).show()
        }
    }


    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        Log.d(TAG, "onRequestPermissionsResult: requestCode=$requestCode")
        when (requestCode) {
            CALL_PERMISSION_REQUEST_CODE -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    Log.d(TAG, "Call permission granted")
                    val number = tvDisplay.text.toString()
                    if (number.isNotEmpty()) {
                        pendingCallNumber = number
                        speak("Calling $number", CALL_UTTERANCE_ID)
                    }
                } else {
                    Log.w(TAG, "Call permission denied")
                    Toast.makeText(this, "Permission denied to make calls", Toast.LENGTH_SHORT).show()
                }
            }
            CONTACTS_PERMISSION_REQUEST_CODE -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    Log.d(TAG, "Contacts permission granted")
                    showContacts()
                } else {
                    Log.w(TAG, "Contacts permission denied")
                    Toast.makeText(this, "Permission denied to read contacts", Toast.LENGTH_SHORT).show()
                }
            }
            RECENT_PERMISSION_REQUEST_CODE -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    showRecent()
                } else {
                    Toast.makeText(this, "Permission denied to read call log", Toast.LENGTH_SHORT).show()
                }
            }
            WRITE_CONTACTS_PERMISSION_REQUEST_CODE -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    saveContact()
                } else {
                    Toast.makeText(this, "Permission denied to save contacts", Toast.LENGTH_SHORT).show()
                }
            }
            WRITE_CALL_LOG_PERMISSION_REQUEST_CODE -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    val contact = recentAdapter.getContactAt(currentRecentIndex)
                    if (contact != null) {
                        deleteCallLog(contact)
                    }
                } else {
                    Toast.makeText(this, "Permission denied to delete call logs", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun deleteLastCharacter() {
        val currentText = tvDisplay.text.toString()
        if (currentText.isNotEmpty()) {
            val removedChar = currentText.last().toString()
            tvDisplay.text = currentText.substring(0, currentText.length - 1)
            speak("removed $removedChar")
            updateContactMatches()
        } else {
            speak("nothing to delete")
        }
    }

    private fun speak(text: String, utteranceId: String? = null, isNaturalText: Boolean = false, queueMode: Int = TextToSpeech.QUEUE_FLUSH) {
        Log.d(TAG, "speak() check: text='$text', SessionActive=$isVoiceSessionActiveGlobal")
        if (isVoiceSessionActiveGlobal) {
            Log.d(TAG, "CRITICAL: Redirecting '$text' to interACTIVE (local TTS should be silent)")
            val intent = Intent("com.example.READ_TEXT").apply {
                putExtra("TEXT", text)
                setPackage("com.example.interactive")
                addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            }
            sendBroadcast(intent)

            // Fix: If this was a call or exit trigger, we must execute the logic manually 
            // since the UtteranceProgressListener won't fire for broadcasted text.
            if (utteranceId == CALL_UTTERANCE_ID) {
                handler.postDelayed({ executePendingCall() }, 500)
            } else if (utteranceId == EXIT_UTTERANCE_ID) {
                handler.postDelayed({ finishAndRemoveTask(); System.exit(0) }, 1000)
            }
            return
        }

        var speakText = when (text) {
            "*" -> "star"
            "#" -> "hash"
            "+" -> "plus"
            else -> text
        }
        
        // If the text contains digits, separate them with spaces to force individual digit reading, 
        // UNLESS isNaturalText is true (for dates/times)
        if (!isNaturalText && speakText.any { it.isDigit() }) {
            speakText = speakText.map { if (it.isDigit()) "$it " else it.toString() }.joinToString("").trim()
        }
        
        tts?.speak(speakText, queueMode, null, utteranceId)
    }

    private fun speakHome(queueMode: Int = TextToSpeech.QUEUE_FLUSH) {
        speak("You are on phone dialer home screen", queueMode = queueMode)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val locale = Locale("en", "IN")
            val result = tts?.setLanguage(locale)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale.US)
            }
            
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                
                override fun onDone(utteranceId: String?) {
                    // Signal interACTIVE that the app is done speaking
                    sendBroadcast(Intent("com.example.APP_SPEECH_FINISHED").apply {
                        setPackage("com.example.interactive")
                    })

                    if (utteranceId == CALL_UTTERANCE_ID) {
                        runOnUiThread { executePendingCall() }
                    } else if (utteranceId == EXIT_UTTERANCE_ID) {
                        runOnUiThread {
                            finish()
                        }
                    }
                }

                override fun onError(utteranceId: String?) {}
            })
            
            val isSosLaunch = intent?.getBooleanExtra("SOS_LAUNCH", false) == true
            if (CallManager.currentCall == null && !isSosLaunch) {
                speak("opened dialer app")
            }
        }
    }

    private fun executePendingCall() {
        val number = pendingCallNumber
        if (number == null || number.isEmpty()) return

        Log.d(TAG, "Executing system call to: $number")
        val telecomManager = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
        val uri = Uri.fromParts("tel", number, null)
        val extras = Bundle()
        selectedSimAccount?.let {
            extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, it)
        }
        try {
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                telecomManager.placeCall(uri, extras)
                pendingCallName?.let { name ->
                    showInCall(name, number)
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this@MainActivity, "Failed to place call: ${e.message}", Toast.LENGTH_SHORT).show()
        }
        
        pendingCallNumber = null
        pendingCallName = null
        selectedSimAccount = null
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
            Log.d(TAG, "dispatchKeyEvent: keyCode=${event.keyCode}, action=${event.action}, navState=$currentNavState, repeat=${event.repeatCount}")
        }
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false // Let system handle volume keys
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (onKeyDown(event.keyCode, event)) return true
        } else if (event.action == KeyEvent.ACTION_UP) {
            if (onKeyUp(event.keyCode, event)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleEnterKey(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val action = event.action

        if (action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount > 0) return true
            lastEnterHandled = true
            Log.d(TAG, "handleEnterKey: ACTION_DOWN handled")
        } else if (action == KeyEvent.ACTION_UP) {
            if (lastEnterHandled) {
                lastEnterHandled = false
                Log.d(TAG, "handleEnterKey: ACTION_UP ignored (already handled by DOWN)")
                return true
            }
            Log.d(TAG, "handleEnterKey: ACTION_UP handling (DOWN was missed)")
        }

        // Logic based on current state
        when (currentNavState) {
            NavigationState.INCOMING_CALL -> {
                answerCall()
                return true
            }
            NavigationState.IN_CALL -> {
                isDisconnecting = true
                endCall()
                return true
            }
            NavigationState.CONTACTS_CONFIRM, NavigationState.RECENT_CONFIRM, NavigationState.CREATE_CONTACT_CONFIRM -> {
                Log.d(TAG, "ENTER in navigation confirm state: $currentNavState")
                handleTripleEnterExit()
                if (enterPressCount < 3) {
                    enterPressRunnable = Runnable {
                        val oldState = currentNavState
                        enterPressCount = 0
                        Log.d(TAG, "Executing navigation confirm Runnable for state: $oldState")
                        when (oldState) {
                            NavigationState.CONTACTS_CONFIRM -> showContacts(true)
                            NavigationState.RECENT_CONFIRM -> showRecent(true)
                            NavigationState.CREATE_CONTACT_CONFIRM -> showCreateContact()
                            else -> {
                                currentNavState = NavigationState.DIALER
                                speakHome()
                            }
                        }
                    }
                    handler.postDelayed(enterPressRunnable!!, MULTI_PRESS_INTERVAL)
                }
                return true
            }
            NavigationState.CONTACTS_LIST -> {
                handleContactsNavigation(keyCode, '\u0000') // Enter doesn't need unicode
                return true
            }
            NavigationState.RECENT_LIST -> {
                handleRecentNavigation(keyCode, '\u0000')
                return true
            }
            NavigationState.SAVE_CONTACT_CONFIRM -> {
                handleSaveConfirmation(keyCode)
                return true
            }
            NavigationState.CONTACT_DELETE_CONFIRM -> {
                val contact = contactsAdapter.getContactAt(currentContactIndex)
                if (contact != null) deleteContact(contact)
                return true
            }
            NavigationState.CONTACT_UPDATE_CONFIRM -> {
                val contact = contactsAdapter.getContactAt(currentContactIndex)
                if (contact != null) showUpdateContact(contact)
                return true
            }
            NavigationState.RECENT_DELETE_CONFIRM -> {
                val contact = recentAdapter.getContactAt(currentRecentIndex)
                if (contact != null) deleteCallLog(contact)
                return true
            }
            NavigationState.RECENT_SAVE_CONFIRM -> {
                val contact = recentAdapter.getContactAt(currentRecentIndex)
                if (contact != null) saveNumberToContacts(contact)
                return true
            }
            NavigationState.CREATING_CONTACT, NavigationState.UPDATING_CONTACT -> {
                handleTripleEnterExit()
                if (enterPressCount < 3) {
                    enterPressRunnable = Runnable {
                        val count = enterPressCount
                        enterPressCount = 0
                        if (count == 1) {
                            val name = tvInputName.text.toString().trim()
                            val number = tvInputNumber.text.toString().trim()
                            if (isNameFieldFocused) {
                                if (name.isEmpty()) {
                                    speak("name is empty")
                                } else {
                                    speak("$name, press plus to write number")
                                }
                            } else {
                                speak(if (number.isEmpty()) "number is empty" else "$number, double press enter to save this contact")
                            }
                        } else if (count == 2) {
                            saveContact()
                        }
                    }
                    handler.postDelayed(enterPressRunnable!!, MULTI_PRESS_INTERVAL)
                }
                return true
            }
            NavigationState.DIALER -> {
                Log.d(TAG, "ENTER in DIALER state")
                handleTripleEnterExit()
                if (enterPressCount < 3) {
                    enterPressRunnable = Runnable {
                        val count = enterPressCount
                        enterPressCount = 0
                        if (count == 1) {
                            val number = tvDisplay.text.toString()
                            if (number.isNotEmpty()) speak(number) else speak("Display is empty")
                        } else if (count == 2) {
                            matchedContactFromTenDigits?.let { performCall(it.phoneNumber) } ?: performCall()
                        }
                    }
                    handler.postDelayed(enterPressRunnable!!, MULTI_PRESS_INTERVAL)
                }
                return true
            }
            else -> {
                Log.d(TAG, "ENTER in unhandled state: $currentNavState")
                return false
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        Log.d(TAG, "onKeyDown: keyCode=$keyCode, navState=$currentNavState")
        
        // Handle NumLock if necessary
        var finalKeyCode = keyCode
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            // Some devices might send unknown for numpad keys if NumLock is off
            // But we'll trust the event's scan code or similar if needed.
        }

        val unicodeChar = event.getUnicodeChar(event.metaState).toChar()

        // 1. Priority: Call-related states
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
            return handleEnterKey(event)
        }

        when (currentNavState) {
            NavigationState.INCOMING_CALL -> {
                handleIncomingCallInput(keyCode)
                return true
            }
            NavigationState.IN_CALL -> {
                handleInCallInput(keyCode)
                return true
            }
            NavigationState.IN_CALL_KEYPAD -> {
                handleInCallKeypadInput(keyCode, KeyEvent.ACTION_DOWN)
                return true
            }
            else -> {} // Continue
        }

        // 2. Navigation Confirmation States
        if (currentNavState == NavigationState.CONTACTS_CONFIRM || 
            currentNavState == NavigationState.RECENT_CONFIRM || 
            currentNavState == NavigationState.CREATE_CONTACT_CONFIRM) {
            
            if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_BACK) {
                Log.d(TAG, "BACK/DEL pressed in confirm state, returning to DIALER")
                currentNavState = NavigationState.DIALER
                speakHome()
                return true
            }
            
            // Cycle through options with + or = (numpad plus)
            if (unicodeChar == '+' || keyCode == KeyEvent.KEYCODE_NUMPAD_ADD || keyCode == KeyEvent.KEYCODE_EQUALS) {
                cycleNavigationState()
                return true
            }

            Log.d(TAG, "Other key $keyCode ignored in confirm state $currentNavState")
            return true
        }

        // 3. Sub-navigation states (Lists, Forms, etc.)
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            when (currentNavState) {
                NavigationState.CONTACTS_LIST -> {
                    hideContacts()
                    return true
                }
                NavigationState.RECENT_LIST -> {
                    hideRecent()
                    return true
                }
                NavigationState.CREATING_CONTACT, NavigationState.UPDATING_CONTACT -> {
                    hideCreateContact()
                    return true
                }
                else -> {} // Fall through to individual handlers or system back
            }
        }

        when (currentNavState) {
            NavigationState.CONTACTS_LIST -> {
                handleContactsNavigation(keyCode, unicodeChar)
                return true
            }
            NavigationState.RECENT_LIST -> {
                handleRecentNavigation(keyCode, unicodeChar)
                return true
            }
            NavigationState.CREATING_CONTACT, NavigationState.UPDATING_CONTACT -> {
                handleCreatingContactInput(keyCode, unicodeChar)
                return true
            }
            NavigationState.SAVE_CONTACT_CONFIRM -> {
                handleSaveConfirmation(keyCode)
                return true
            }
            NavigationState.SIM_SELECTION -> {
                handleSimSelection(keyCode)
                return true
            }
            NavigationState.CONTACT_DELETE_CONFIRM -> {
                handleContactDeleteConfirm(keyCode, unicodeChar)
                return true
            }
            NavigationState.CONTACT_UPDATE_CONFIRM -> {
                handleContactUpdateConfirm(keyCode, unicodeChar)
                return true
            }
            NavigationState.RECENT_DELETE_CONFIRM -> {
                handleRecentDeleteConfirm(keyCode, unicodeChar)
                return true
            }
            NavigationState.RECENT_SAVE_CONFIRM -> {
                handleRecentSaveConfirm(keyCode)
                return true
            }
            else -> {} // Must be DIALER or similar
        }

        // 4. Dialer State
        if (event.repeatCount > 0) return true
        pressedKeys.add(keyCode)

        if (unicodeChar == '+' || keyCode == KeyEvent.KEYCODE_NUMPAD_ADD || keyCode == KeyEvent.KEYCODE_EQUALS) {
            cycleNavigationState()
            return true
        }

        // Standard Dialer Keys
        if (unicodeChar in "123456789*#") {
            appendChar(unicodeChar.toString())
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_0 || keyCode == KeyEvent.KEYCODE_NUMPAD_0) {
            event.startTracking()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_STAR || keyCode == KeyEvent.KEYCODE_NUMPAD_MULTIPLY) {
            appendChar("*")
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_SLASH || keyCode == KeyEvent.KEYCODE_NUMPAD_DIVIDE) {
            appendChar("#")
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            deleteLastCharacter()
            return true
        }

        return super.onKeyDown(keyCode, event)
    }

    private fun cycleNavigationState() {
        when (currentNavState) {
            NavigationState.DIALER -> {
                currentNavState = NavigationState.CONTACTS_CONFIRM
                speak("press enter to go to contacts")
            }
            NavigationState.CONTACTS_CONFIRM -> {
                currentNavState = NavigationState.CREATE_CONTACT_CONFIRM
                speak("press enter to create new contact")
            }
            NavigationState.CREATE_CONTACT_CONFIRM -> {
                currentNavState = NavigationState.RECENT_CONFIRM
                speak("press enter to list call history")
            }
            NavigationState.RECENT_CONFIRM -> {
                currentNavState = NavigationState.DIALER
                speak("dialer in use now")
            }
            else -> {
                // If in a list, maybe + should scroll or something? 
                // But cycleNavigationState is only called from Dialer/Confirm states.
            }
        }
    }

    private fun handleInCallInput(keyCode: Int) {
        when (keyCode) {
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> toggleMute()
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> {
                CallManager.switchAudioRoute()
            }
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> toggleHold()
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> showInCallKeypad()
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                isDisconnecting = true
                endCall()
            }
        }
    }

    private fun handleInCallKeypadInput(keyCode: Int, action: Int) {
        val digit = when (keyCode) {
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> '0'
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> '1'
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> '2'
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> '3'
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> '4'
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> '5'
            KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> '6'
            KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> '7'
            KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> '8'
            KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> '9'
            KeyEvent.KEYCODE_STAR, KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> '*'
            KeyEvent.KEYCODE_POUND, KeyEvent.KEYCODE_NUMPAD_DIVIDE, KeyEvent.KEYCODE_SLASH -> '#'
            else -> null
        }

        if (digit != null) {
            if (action == KeyEvent.ACTION_DOWN) {
                CallManager.playDtmf(digit)
                tvDtmfDigits.append(digit.toString())
                speak(digit.toString())
            } else {
                CallManager.stopDtmf()
            }
        } else if (keyCode == KeyEvent.KEYCODE_DEL && action == KeyEvent.ACTION_DOWN) {
            hideInCallKeypad()
        }
    }

    private fun handleSimSelection(keyCode: Int) {
        val simIndex = when (keyCode) {
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> 0
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> 1
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> 2
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> 3
            else -> -1
        }

        if (simIndex != -1 && simIndex < availableSimAccounts.size) {
            selectSim(simIndex)
        } else if (keyCode == KeyEvent.KEYCODE_DEL) {
            hideSimSelection()
        }
    }

    private fun showSimSelectionUI() {
        dialerLayout.visibility = View.GONE
        contactsContainer.visibility = View.GONE
        recentContainer.visibility = View.GONE
        simSelectionContainer.visibility = View.VISIBLE

        val carriers = getCarrierNames(this)
        
        // Show labels and set click listeners
        if (availableSimAccounts.isNotEmpty()) {
            btnSim1.text = carriers.first
            btnSim1.setOnClickListener { selectSim(0) }
            btnSim1.visibility = View.VISIBLE
        } else {
            btnSim1.visibility = View.GONE
        }

        if (availableSimAccounts.size > 1) {
            btnSim2.text = carriers.second
            btnSim2.setOnClickListener { selectSim(1) }
            btnSim2.visibility = View.VISIBLE
        } else {
            btnSim2.visibility = View.GONE
        }
    }

    private fun selectSim(index: Int) {
        if (index < availableSimAccounts.size) {
            selectedSimAccount = availableSimAccounts[index]
            simSelectionContainer.visibility = View.GONE
            // Nav state will be updated by speak flow logic if needed, but DIALER is a safe fallback
            currentNavState = NavigationState.DIALER 
            
            val carriers = getCarrierNames(this)
            val label = if (index == 0) carriers.first else carriers.second
            speak("Calling $pendingCallName on $label", CALL_UTTERANCE_ID)
        }
    }

    private fun hideSimSelection() {
        simSelectionContainer.visibility = View.GONE
        dialerLayout.visibility = View.VISIBLE
        currentNavState = NavigationState.DIALER
        speakHome()
    }

    private fun handleContactDeleteConfirm(keyCode: Int, unicodeChar: Char) {
        val contact = contactsAdapter.getContactAt(currentContactIndex) ?: return
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
            deleteContact(contact)
        } else if (keyCode == KeyEvent.KEYCODE_DEL) {
            hideContacts()
            speak("cancelled deletion, back to dialer")
        } else if (keyCode == KeyEvent.KEYCODE_STAR || keyCode == KeyEvent.KEYCODE_NUMPAD_MULTIPLY || unicodeChar == '*') {
            currentNavState = NavigationState.CONTACT_UPDATE_CONFIRM
            speak("press enter to update ${contact.name}, backspace to cancel")
        }
    }

    private fun handleContactUpdateConfirm(keyCode: Int, unicodeChar: Char) {
        val contact = contactsAdapter.getContactAt(currentContactIndex) ?: return
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
            showUpdateContact(contact)
        } else if (keyCode == KeyEvent.KEYCODE_DEL) {
            hideContacts()
            speak("cancelled update, back to dialer")
        } else if (keyCode == KeyEvent.KEYCODE_STAR || keyCode == KeyEvent.KEYCODE_NUMPAD_MULTIPLY || unicodeChar == '*') {
            currentNavState = NavigationState.CONTACT_DELETE_CONFIRM
            speak("press enter to delete ${contact.name}, backspace to cancel, or star for other options")
        }
    }

    private fun showUpdateContact(contact: Contact) {
        dialerLayout.visibility = View.GONE
        createContactContainer.visibility = View.VISIBLE
        formKeypadGrid.visibility = View.GONE
        recentContainer.visibility = View.GONE
        contactsContainer.visibility = View.GONE
        inCallContainer.visibility = View.GONE
        
        tvContactTitle.text = "Updating contact"
        isUpdatingExistingContact = true
        
        // Pre-fill existing data
        tvInputName.setText(contact.name)
        tvInputNumber.setText(contact.phoneNumber ?: "")
        
        isNameFieldFocused = true
        currentNavState = NavigationState.UPDATING_CONTACT
        speak("update name")
    }

    private fun deleteContact(contact: Contact) {
        Thread {
            try {
                val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, contact.id)
                val deleted = contentResolver.delete(uri, null, null)
                
                if (deleted > 0) {
                    runOnUiThread {
                        speak("${contact.name} deleted")
                        currentContactIndex = -1
                        currentNavState = NavigationState.CONTACTS_LIST
                        fetchContacts() // Refresh the list
                    }
                } else {
                    runOnUiThread {
                        speak("Failed to delete ${contact.name}")
                        currentNavState = NavigationState.CONTACTS_LIST
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    speak("Error deleting contact")
                    currentNavState = NavigationState.DIALER
                }
            }
        }.start()
    }

    private fun updateContact(contact: Contact, newName: String, newNumber: String) {
        Thread {
            try {
                val operations = arrayListOf<android.content.ContentProviderOperation>()

                // Update Name
                operations.add(
                    android.content.ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                        .withSelection(
                            "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                            arrayOf(contact.id, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                        )
                        .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, newName)
                        .build()
                )

                // Update Number
                operations.add(
                    android.content.ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                        .withSelection(
                            "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                            arrayOf(contact.id, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                        )
                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, newNumber)
                        .build()
                )

                contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)

                runOnUiThread {
                    speak("contact saved")
                    showContacts(true) // Return to contacts list
                    fetchContacts() // Refresh list
                }
            } catch (e: Exception) {
                runOnUiThread {
                    speak("Failed to update contact")
                    showContacts()
                }
            }
        }.start()
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        Log.d(TAG, "onKeyUp: keyCode=$keyCode, navState=$currentNavState")
        
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
            return handleEnterKey(event)
        }

        if (isDisconnecting && (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_DPAD_CENTER)) {
            isDisconnecting = false
            return true
        }
        if (currentNavState == NavigationState.IN_CALL_KEYPAD) {
            handleInCallKeypadInput(keyCode, KeyEvent.ACTION_UP)
            return true
        }
        if (currentNavState != NavigationState.DIALER && 
            currentNavState != NavigationState.CONTACTS_LIST && 
            currentNavState != NavigationState.RECENT_LIST) return true

        pressedKeys.remove(keyCode)
        if ((keyCode == KeyEvent.KEYCODE_0 || keyCode == KeyEvent.KEYCODE_NUMPAD_0) && !event.isCanceled) {
            appendChar("0")
            return true
        }
        return false
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (contactsContainer.visibility == View.VISIBLE || 
            recentContainer.visibility == View.VISIBLE ||
            createContactContainer.visibility == View.VISIBLE) return false
        if (keyCode == KeyEvent.KEYCODE_0 || keyCode == KeyEvent.KEYCODE_NUMPAD_0) {
            return true
        }
        return false
    }

    private fun updateLockScreenVisibility(show: Boolean) {
        Log.d(TAG, "updateLockScreenVisibility: $show")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(show)
            setTurnScreenOn(show)
        } else {
            @Suppress("DEPRECATION")
            if (show) {
                window.addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                )
            } else {
                window.clearFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                )
            }
        }
    }

    private fun clearSequentialRunnables() {
        sequentialRunnables.forEach { handler.removeCallbacks(it) }
        sequentialRunnables.clear()
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy")
        clearSequentialRunnables()
        contentResolver.unregisterContentObserver(contactsObserver)
        try {
            unregisterReceiver(sessionReceiver)
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering sessionReceiver", e)
        }
        tts?.stop()
        tts?.shutdown()
        CallManager.onCallChanged = null
        CallManager.onAudioStateChanged = null
        super.onDestroy()
    }

    companion object {
        var isVoiceSessionActiveGlobal = false
    }
}


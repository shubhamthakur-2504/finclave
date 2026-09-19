package com.finclave.logger.ui

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.finclave.logger.data.SmsInboxDumper
import com.finclave.logger.data.SpikeDatabase
import com.finclave.logger.data.entity.HealthLogEntity
import com.finclave.logger.data.entity.NotificationEntity
import com.finclave.logger.data.entity.SmsEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val db = SpikeDatabase.getInstance(application)
    private val smsInboxDumper = SmsInboxDumper(application)

    val notifications: StateFlow<List<NotificationEntity>> = db.notificationDao().getAllNotifications()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val financialNotifications: StateFlow<List<NotificationEntity>> = db.notificationDao().getFinancialNotifications()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val smsList: StateFlow<List<SmsEntity>> = db.smsDao().getAllSms()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val healthLogs: StateFlow<List<HealthLogEntity>> = db.healthLogDao().getRecentHealthLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val notificationCount: StateFlow<Int> = db.notificationDao().getNotificationCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val financialNotificationCount: StateFlow<Int> = db.notificationDao().getFinancialNotificationCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val smsCount: StateFlow<Int> = db.smsDao().getSmsCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val latestNotification: StateFlow<NotificationEntity?> = db.notificationDao().getLatestNotification()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _isListenerEnabled = MutableStateFlow(false)
    val isListenerEnabled: StateFlow<Boolean> = _isListenerEnabled.asStateFlow()

    private val _isBatteryOptimizationIgnored = MutableStateFlow(false)
    val isBatteryOptimizationIgnored: StateFlow<Boolean> = _isBatteryOptimizationIgnored.asStateFlow()

    private val _isSmsPermissionGranted = MutableStateFlow(false)
    val isSmsPermissionGranted: StateFlow<Boolean> = _isSmsPermissionGranted.asStateFlow()

    private val _isDumpingSms = MutableStateFlow(false)
    val isDumpingSms: StateFlow<Boolean> = _isDumpingSms.asStateFlow()

    private val _lastDumpMessage = MutableStateFlow<String?>(null)
    val lastDumpMessage: StateFlow<String?> = _lastDumpMessage.asStateFlow()

    init {
        checkSystemPermissions()
    }

    fun checkSystemPermissions() {
        val context = getApplication<Application>()

        // 1. Notification Listener Access
        val enabledListeners = NotificationManagerCompat.getEnabledListenerPackages(context)
        _isListenerEnabled.value = enabledListeners.contains(context.packageName)

        // 2. Battery Optimization
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        _isBatteryOptimizationIgnored.value = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false

        // 3. SMS Permission
        val readSms = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        _isSmsPermissionGranted.value = readSms
    }

    fun triggerSmsDump() {
        if (_isDumpingSms.value) return
        _isDumpingSms.value = true
        _lastDumpMessage.value = "Scanning SMS Inbox..."

        viewModelScope.launch {
            val result = smsInboxDumper.dumpBankSms(limit = 1500)
            _isDumpingSms.value = false
            result.onSuccess { count ->
                _lastDumpMessage.value = "Successfully scanned & ingested $count financial SMS!"
            }.onFailure { err ->
                _lastDumpMessage.value = "SMS Dump failed: ${err.localizedMessage}"
            }
        }
    }

    fun sendTestNotification() {
        val context = getApplication<Application>()
        val channelId = "finclave_test_channel"
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "Test Notifications", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Used to verify FinClave notification listener capture"
            }
            manager.createNotificationChannel(channel)
        }

        val testNotification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Paid ₹150 to Chai Point")
            .setContentText("UPI/1234567890/Success. Ref: UPI-987654321")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("Paid ₹150 to Chai Point via UPI. Transaction ID: UPI-987654321. Debited from A/C XX1234.")
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        manager.notify(1001, testNotification)

        viewModelScope.launch {
            db.healthLogDao().insert(
                HealthLogEntity(
                    timestamp = System.currentTimeMillis(),
                    eventType = "TEST_TRIGGERED",
                    details = "Dispatched test UPI notification (ID: 1001)"
                )
            )
        }
    }

    fun clearAllLogs() {
        viewModelScope.launch {
            db.notificationDao().clearAll()
            db.smsDao().clearAll()
            db.healthLogDao().clearAll()
        }
    }

    suspend fun generateExportJson(): String = withContext(Dispatchers.IO) {
        val root = JSONObject()

        // Device Metadata
        val deviceMeta = JSONObject().apply {
            put("manufacturer", Build.MANUFACTURER)
            put("model", Build.MODEL)
            put("brand", Build.BRAND)
            put("sdkInt", Build.VERSION.SDK_INT)
            put("release", Build.VERSION.RELEASE)
            put("exportedAt", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        }
        root.put("device", deviceMeta)

        // Notifications
        val notifsList = db.notificationDao().getAllNotificationsSnapshot()
        val notifsArray = JSONArray()
        for (n in notifsList) {
            val item = JSONObject().apply {
                put("id", n.id)
                put("packageName", n.packageName)
                put("postTime", n.postTime)
                put("formattedTime", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(n.postTime)))
                put("title", n.title ?: "")
                put("text", n.text ?: "")
                put("bigText", n.bigText ?: "")
                put("subText", n.subText ?: "")
                put("isFinancial", n.isFinancial)
                put("detectedApp", n.detectedApp ?: "")
                try {
                    put("extras", JSONObject(n.extrasJson))
                } catch (e: Exception) {
                    put("extrasRaw", n.extrasJson)
                }
            }
            notifsArray.put(item)
        }
        root.put("notifications", notifsArray)

        // SMS
        val smsAll = db.smsDao().getAllSmsSnapshot()
        val smsArray = JSONArray()
        for (s in smsAll) {
            val item = JSONObject().apply {
                put("id", s.id)
                put("sender", s.sender)
                put("timestamp", s.timestamp)
                put("formattedTime", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(s.timestamp)))
                put("body", s.body)
                put("isFinancial", s.isFinancial)
                put("sourceType", s.sourceType)
            }
            smsArray.put(item)
        }
        root.put("sms", smsArray)

        // Health Logs
        val logs = db.healthLogDao().getAllHealthLogsSnapshot()
        val logsArray = JSONArray()
        for (l in logs) {
            val item = JSONObject().apply {
                put("timestamp", l.timestamp)
                put("eventType", l.eventType)
                put("details", l.details)
            }
            logsArray.put(item)
        }
        root.put("healthLogs", logsArray)

        root.toString(2)
    }
}

package com.example.androidsmsapp

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.telephony.TelephonyManager
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class HeadlessSmsSendService : Service() {

    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> }
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != TelephonyManager.ACTION_RESPOND_VIA_MESSAGE) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val target = parseSmsLaunchIntent(intent)
        val body = target?.initialBody?.takeIf { it.isNotBlank() }
        val recipients = target?.recipients.orEmpty()
            .ifEmpty { listOfNotNull(target?.address?.takeIf { it.isNotBlank() }) }

        if (recipients.isEmpty() || body == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val appContext = applicationContext
        serviceScope.launch {
            try {
                for (recipient in recipients) {
                    SmsRepository.sendSms(appContext, recipient, body)
                }
            } finally {
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }
}

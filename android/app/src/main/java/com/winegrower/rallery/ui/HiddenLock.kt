package com.winegrower.rallery.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import com.winegrower.rallery.ui.theme.Palette

/**
 * Keeps hidden files behind the lock of the phone itself: a fingerprint, a face or its code.
 * Open until the hidden files or the app are left.
 */
class HiddenLock(private val context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    var enabled by mutableStateOf(prefs.getBoolean("lock_hidden", true))
        private set
    var opened by mutableStateOf(false)
    /** A phone without a lock has nothing to ask for. */
    var available by mutableStateOf(check())
        private set
    val active: Boolean get() = enabled && available

    fun refresh() {
        available = check()
    }

    fun enable(value: Boolean) {
        enabled = value
        prefs.edit().putBoolean("lock_hidden", value).apply()
    }

    private fun check() = context.getSystemService(KeyguardManager::class.java).isDeviceSecure
}

fun Context.activity(): Activity? = generateSequence(this) { (it as? ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? Activity }

/** Locks when the app is left, and with an active lock or [always] keeps what is on the screen out of screenshots and the list of recent apps. */
@Composable
fun GuardHidden(lock: HiddenLock, always: Boolean, onLeave: () -> Unit) {
    val activity = LocalContext.current.activity() ?: return
    val leave by rememberUpdatedState(onLeave)
    LifecycleStartEffect(lock) {
        lock.refresh()
        onStopOrDispose {
            if (!activity.isChangingConfigurations) {
                lock.opened = false
                leave()
            }
        }
    }
    if (lock.active || always) {
        DisposableEffect(activity) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        }
    }
}

@Composable
fun LockScreen(lock: HiddenLock, onLeave: () -> Unit) {
    val context = LocalContext.current
    var asked by remember { mutableStateOf(false) }
    val leave by rememberUpdatedState(onLeave)
    val old = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (it.resultCode == Activity.RESULT_OK) lock.opened = true }
    var signal by remember { mutableStateOf<CancellationSignal?>(null) }
    fun ask() {
        asked = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            signal?.cancel()
            signal = CancellationSignal().also { prompt(context, it) { lock.opened = true } }
        } else {
            @Suppress("DEPRECATION")
            val intent = context.getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent("Скрытые файлы", "Подтвердите, что это вы")
            if (intent != null) old.launch(intent) else lock.refresh()
        }
    }
    // Asks by itself once; after a refusal there is the button.
    LifecycleResumeEffect(Unit) {
        if (!asked) ask()
        onPauseOrDispose { }
    }
    DisposableEffect(Unit) { onDispose { signal?.cancel() } }
    BackHandler { leave() }
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Icon(Icons.Filled.Lock, null, Modifier.size(56.dp), tint = Palette.rust)
        Text("Скрытые файлы закрыты", style = MaterialTheme.typography.titleLarge)
        Text("Нужен отпечаток, лицо или код блокировки телефона", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = ::ask) { Text("Открыть") }
        TextButton(onClick = onLeave) { Text("Назад") }
    }
}

@RequiresApi(Build.VERSION_CODES.R)
private fun prompt(context: Context, signal: CancellationSignal, onDone: () -> Unit) {
    val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onDone()
    }
    BiometricPrompt.Builder(context)
        .setTitle("Скрытые файлы")
        .setSubtitle("Подтвердите, что это вы")
        .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
        .build()
        .authenticate(signal, context.mainExecutor, callback)
}

package com.rescuegrid.ai

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.rescuegrid.ai.data.Api
import com.rescuegrid.ai.data.Identity
import com.rescuegrid.ai.data.Prefs
import com.rescuegrid.ai.data.Repository
import com.rescuegrid.ai.data.RescueDb
import com.rescuegrid.ai.data.unb64
import com.rescuegrid.ai.mesh.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre
import java.util.concurrent.TimeUnit

class RescueApp : Application() {
    lateinit var repository: Repository
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _online = MutableStateFlow(false)
    /** True only for a network Android has validated as reaching the internet. */
    val online = _online.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
        val prefs = Prefs(this)
        val identity = Identity(prefs)
        val authority = BuildConfig.AUTHORITY_PUBLIC_KEY.takeIf { it.isNotBlank() }?.unb64()
        val api = Api({ prefs.settings.value.apiBaseUrl }, identity)
        repository = Repository(RescueDb.open(this), prefs, identity, api, authority, scope)
        // A new message goes up at once when there is internet. WorkManager covers the case where this
        // process is gone by the time a network appears.
        val uploadRequests = Channel<Unit>(Channel.CONFLATED)
        repository.onNeedsSync = {
            uploadRequests.trySend(Unit)
            SyncWorker.enqueue(this)
        }
        scope.launch {
            for (request in uploadRequests) {
                if (online.value) repository.upload()
                delay(1_500) // several messages arriving together share one request
            }
        }

        val notifier = Notifier(this, repository)
        scope.launch { repository.incoming.collect { notifier.show(it) } }

        watchConnectivity()
        scope.launch {
            // While the process lives and there is internet, keep this phone current.
            online.collectLatest { connected ->
                while (connected) {
                    repository.sync()
                    delay(30_000)
                }
            }
        }
        SyncWorker.schedulePeriodic(this)
    }

    private fun watchConnectivity() {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                _online.value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }

            override fun onLost(network: Network) {
                _online.value = false
            }
        })
    }
}

val Context.repository: Repository get() = (applicationContext as RescueApp).repository

/** Finite background upload when a network appears. Bluetooth is never run from here. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        if (applicationContext.repository.sync()) Result.success()
        else if (runAttemptCount < 5) Result.retry() else Result.failure()

    companion object {
        private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(constraints).build()
            WorkManager.getInstance(context).enqueueUniqueWork("sync-now", ExistingWorkPolicy.KEEP, request)
        }

        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(constraints).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("sync-periodic", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}

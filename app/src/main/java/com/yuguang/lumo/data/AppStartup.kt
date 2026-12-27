package com.yuguang.lumo.data

import android.util.Log
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.di.AppScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** Do not construct Room or a DAO during Hilt injection into Application.onCreate. */
@Singleton
class AppStartup @Inject constructor(
    private val database: Provider<AppDatabase>,
    @AppScope private val scope: CoroutineScope,
) {
    fun run() {
        scope.launch(Dispatchers.IO) {
            try {
                // DatabaseOpener owns migrations, quarantine and interrupted turn recovery.
                database.get()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A foreground request can retry the normal provider if warm-up failed.
                Log.w("AppStartup", "Database warm-up unavailable")
            }
        }
    }
}

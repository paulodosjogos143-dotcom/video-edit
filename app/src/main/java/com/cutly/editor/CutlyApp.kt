package com.cutly.editor

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.cutly.editor.data.ProjectRepository
import com.cutly.editor.data.SettingsRepository
import com.cutly.editor.media.ThumbnailCache
import com.cutly.editor.perf.PerformanceManager

/** Application entry point: initializes shared services. */
class CutlyApp : Application() {

    override fun onCreate() {
        super.onCreate()
        ServiceLocator.init(this)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_EXPORT,
                    getString(R.string.export_notification_channel),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    companion object {
        const val CHANNEL_EXPORT = "cutly_export"

        /** Application context for code that runs before any Activity exists. */
        val appContext: android.content.Context
            get() = ServiceLocator.application
    }
}

/** Tiny manual dependency container (keeps the architecture simple and explicit). */
object ServiceLocator {
    lateinit var application: Application
        private set

    lateinit var settings: SettingsRepository
        private set

    lateinit var projects: ProjectRepository
        private set

    lateinit var performance: PerformanceManager
        private set

    lateinit var thumbnails: ThumbnailCache
        private set

    fun init(app: Application) {
        if (::application.isInitialized) return
        application = app
        settings = SettingsRepository(app)
        performance = PerformanceManager(app, settings)
        projects = ProjectRepository(app)
        thumbnails = ThumbnailCache(app, performance)
    }
}

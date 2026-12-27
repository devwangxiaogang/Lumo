package com.yuguang.lumo

import android.app.Application
import com.yuguang.lumo.data.AppStartup
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/** Hilt 入口。依赖在进程内单例，会话库和密钥存储随应用存活。 */
@HiltAndroidApp
class AiApplication : Application() {
    @Inject
    lateinit var startup: AppStartup

    override fun onCreate() {
        super.onCreate()
        // 只调度后台预热。上一进程残留的任务在数据库首次打开时收尾。
        startup.run()
    }
}

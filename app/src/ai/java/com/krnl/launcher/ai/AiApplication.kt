package com.krnl.launcher.ai

import android.app.Application
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class AiApplication : Application() {
    val ioExecutor: ExecutorService = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "lumo-ai-io").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }
}

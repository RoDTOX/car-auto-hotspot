package com.carautohotspot.app.hotspot

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.carautohotspot.app.IShizukuHotspotService
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object ShizukuHotspotController {

    const val SHIZUKU_REQUEST_CODE = 1001

    enum class Status {
        NOT_RUNNING,
        NO_PERMISSION,
        READY
    }

    fun getStatus(): Status {
        return try {
            if (!Shizuku.pingBinder()) {
                Status.NOT_RUNNING
            } else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Status.NO_PERMISSION
            } else {
                Status.READY
            }
        } catch (_: Throwable) {
            Status.NOT_RUNNING
        }
    }

    fun requestPermission() {
        try {
            if (Shizuku.pingBinder() && !Shizuku.isPreV11()) {
                Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
            }
        } catch (_: Throwable) {
            // Ignore when Shizuku is unavailable
        }
    }

    /**
     * Synchronously attempts to toggle hotspot via Shizuku UserService.
     * Must be called off the main thread.
     */
    fun trySetHotspot(context: Context, enable: Boolean): Boolean {
        if (getStatus() != Status.READY) return false

        val latch = CountDownLatch(1)
        val success = AtomicBoolean(false)

        val userServiceArgs = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuHotspotUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_hotspot")
            .debuggable(false)
            .version(1)

        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                try {
                    val hotspotService = IShizukuHotspotService.Stub.asInterface(service)
                    success.set(hotspotService?.setHotspotEnabled(enable) == true)
                } catch (_: Throwable) {
                    success.set(false)
                } finally {
                    try {
                        Shizuku.unbindUserService(userServiceArgs, this, true)
                    } catch (_: Throwable) {
                    }
                    latch.countDown()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                latch.countDown()
            }
        }

        return try {
            Shizuku.bindUserService(userServiceArgs, connection)
            latch.await(4, TimeUnit.SECONDS)
            success.get()
        } catch (_: Throwable) {
            false
        }
    }
}

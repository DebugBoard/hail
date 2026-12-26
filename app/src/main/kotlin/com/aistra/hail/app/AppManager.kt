package com.aistra.hail.app

import android.content.Intent
import android.content.pm.PackageManager
import com.aistra.hail.BuildConfig
import com.aistra.hail.utils.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

object AppManager {
    private val useShizuku: Boolean
        get() = runCatching {
            Shizuku.pingBinder() && !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    val lockScreen: Boolean
        get() = if (useShizuku) HShizuku.lockScreen else HShell.lockScreen

    fun isAppFrozen(packageName: String): Boolean = HPackages.isAppSuspended(packageName)

    fun setListFrozen(frozen: Boolean, vararg appInfo: AppInfo): String? {
        val excludeMe = appInfo.filter { it.packageName != BuildConfig.APPLICATION_ID }
        if (excludeMe.isEmpty()) return "0"
        var i = 0
        var denied = false
        var name = String()
        if (useShizuku) {
            excludeMe.forEach {
                when {
                    HShizuku.setAppSuspended(it.packageName, frozen) -> {
                        i++
                        name = it.name.toString()
                    }

                    it.applicationInfo != null -> denied = true
                }
            }
        } else {
            val installed = excludeMe.filter { it.applicationInfo != null }
            HShell.setAppsFrozen(installed.map { it.packageName }, frozen)
            installed.forEach {
                if (isAppFrozen(it.packageName) == frozen) {
                    i++
                    name = it.name.toString()
                } else {
                    denied = true
                }
            }
        }
        return if (denied && i == 0) null else if (i == 1) name else i.toString()
    }

    fun setAppFrozen(packageName: String, frozen: Boolean): Boolean =
        packageName != BuildConfig.APPLICATION_ID &&
            if (useShizuku) HShizuku.setAppSuspended(packageName, frozen)
            else HShell.setAppsFrozen(listOf(packageName), frozen)

    fun uninstallApp(packageName: String): Boolean {
        if (if (useShizuku) HShizuku.uninstallApp(packageName) else HShell.uninstallApp(packageName)) {
            return true
        }
        HUI.startActivity(Intent.ACTION_DELETE, HPackages.packageUri(packageName))
        return false
    }

    fun reinstallApp(packageName: String): Boolean =
        if (useShizuku) HShizuku.reinstallApp(packageName) else HShell.reinstallApp(packageName)

    suspend fun execute(command: String): Pair<Int, String?> = withContext(Dispatchers.IO) {
        if (useShizuku) HShizuku.execute(command) else HShell.execute(command, true)
    }
}
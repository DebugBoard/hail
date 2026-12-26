package com.aistra.hail.utils

import android.os.Build
import androidx.annotation.RequiresApi

object HShell {
    private val userArg: String
        get() = "--user ${HPackages.myUserId}"

    private fun isSafePackage(packageName: String): Boolean =
        packageName.isNotEmpty() && packageName.all { it.isLetterOrDigit() || it == '.' || it == '_' }

    fun execute(command: String, root: Boolean): Pair<Int, String?> = runCatching {
        ProcessBuilder(if (root) "su" else "sh").redirectErrorStream(true).start().run {
            outputStream.use { it.write(command.toByteArray()) }
            waitFor() to inputStream.bufferedReader().use { it.readText() }.also { destroy() }
        }
    }.getOrElse { 1 to it.stackTraceToString() }

    private fun execSU(command: String) = execute(command, true)

    val checkSU get() = execSU("whoami").first == 0

    val lockScreen get() = execSU("input keyevent KEYCODE_POWER").first == 0

    fun setAppsFrozen(packages: List<String>, frozen: Boolean): Boolean {
        val valid = packages.filter(::isSafePackage)
        if (valid.isEmpty()) return true
        val u = userArg
        val script = buildString {
            for (pkg in valid) {
                if (frozen) {
                    // Suspend first so system_server blocks any respawn when force-stop kills the app.
                    append("pm suspend ").append(u).append(' ').append(pkg).append(" || exit 1\n")
                    if (HTarget.P) {
                        append("appops set ").append(u).append(' ').append(pkg).append(" RUN_ANY_IN_BACKGROUND ignore\n")
                    }
                    append("am force-stop ").append(u).append(' ').append(pkg).append('\n')
                } else {
                    append("pm unsuspend ").append(u).append(' ').append(pkg).append(" || exit 1\n")
                    if (HTarget.P) {
                        append("appops set ").append(u).append(' ').append(pkg).append(" RUN_ANY_IN_BACKGROUND allow\n")
                    }
                }
            }
        }
        return execSU(script).first == 0
    }

    fun forceStopApp(packageName: String): Boolean = execSU("am force-stop $userArg $packageName").first == 0

    fun setAppDisabled(packageName: String, disabled: Boolean): Boolean =
        execSU("pm ${if (disabled) "disable" else "enable"} $userArg $packageName").first == 0

    fun setAppHidden(packageName: String, hidden: Boolean): Boolean =
        execSU("pm ${if (hidden) "hide" else "unhide"} $userArg $packageName").first == 0

    fun setAppSuspended(packageName: String, suspended: Boolean): Boolean =
        setAppsFrozen(listOf(packageName), suspended)

    fun uninstallApp(packageName: String) = execSU(
        "pm ${if (HPackages.canUninstallNormally(packageName)) "uninstall" else "uninstall $userArg"} $packageName"
    ).first == 0

    fun reinstallApp(packageName: String) = execSU("pm install-existing $userArg $packageName").first == 0

    @RequiresApi(Build.VERSION_CODES.P)
    fun setAppRestricted(packageName: String, restricted: Boolean) = execSU(
        "appops set $userArg $packageName RUN_ANY_IN_BACKGROUND ${if (restricted) "ignore" else "allow"}"
    ).first == 0

    fun grantPermission(packageName: String, permission: String) =
        execSU("pm grant $userArg $packageName $permission").first == 0
}
package com.aistra.hail.xposed

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentSender
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.service.quicksettings.TileService
import android.util.Log
import androidx.annotation.RequiresApi
import com.aistra.hail.BuildConfig
import com.aistra.hail.app.HailApi
import com.aistra.hail.utils.HTarget
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.reflect.Field
import java.lang.reflect.Method

class LaunchAppHook : XposedModule() {
    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        if (!HTarget.O) return
        hookSystemServer(param.classLoader)
        hookProcessList(param.classLoader)
    }

    @Throws(Throwable::class)
    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        if (!HTarget.O || !param.isFirstPackage || param.packageName == BuildConfig.APPLICATION_ID) {
            return
        }
        hookLauncherApp()
    }

    private fun hookSystemServer(classLoader: ClassLoader) {
        runCatching {
            val interceptorClass = runCatching {
                classLoader.loadClass("com.android.server.wm.ActivityStartInterceptor")
            }.getOrElse {
                classLoader.loadClass("com.android.server.am.ActivityStartInterceptor")
            }
            val method = interceptorClass.getDeclaredMethod("interceptSuspendedPackageIfNeeded")
            val refs = InterceptorRefs(interceptorClass)
            hook(method).intercept { chain -> interceptSuspendedLaunch(chain, refs) }
            // Deoptimize callers so ART AOT inlining in services.odex cannot bypass our hook.
            interceptorClass.declaredMethods
                .filter { it.name == "intercept" || it.name == "interceptInternal" }
                .forEach { deoptimize(it) }
        }.onFailure {
            log(Log.ERROR, TAG, "Failed to hook ActivityStartInterceptor", it)
        }
    }

    private fun interceptSuspendedLaunch(chain: XposedInterface.Chain, refs: InterceptorRefs): Any? {
        val interceptor = chain.thisObject ?: return chain.proceed()
        val redirected = runCatching {
            val aInfo = refs.aInfo.get(interceptor) as? ActivityInfo ?: return@runCatching false
            val appInfo = aInfo.applicationInfo ?: return@runCatching false
            if (appInfo.flags and ApplicationInfo.FLAG_SUSPENDED == 0) return@runCatching false

            val targetPkg = appInfo.packageName ?: return@runCatching false
            val callingPkg = refs.callingPackage.get(interceptor) as? String
            if (targetPkg == BuildConfig.APPLICATION_ID || callingPkg == BuildConfig.APPLICATION_ID) {
                return@runCatching false
            }

            val callingUid = refs.callingUid.getInt(interceptor)
            val realCallingPid = refs.realCallingPid.getInt(interceptor)
            val realCallingUid = refs.realCallingUid.getInt(interceptor)
            val userId = refs.userId.getInt(interceptor)
            val startFlags = refs.startFlags.getInt(interceptor)
            val supervisor = refs.supervisor.get(interceptor) ?: return@runCatching false

            val intentSender = refs.createIntentSender.invoke(
                interceptor, callingUid, PendingIntent.FLAG_IMMUTABLE
            ) as? IntentSender ?: return@runCatching false

            val hailIntent = HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, targetPkg)
                .setPackage(BuildConfig.APPLICATION_ID)
                .putExtra(Intent.EXTRA_INTENT, intentSender)

            val rInfo = resolveHailIntent(supervisor, hailIntent, userId) ?: return@runCatching false
            val resolvedAInfo = resolveHailActivity(supervisor, hailIntent, rInfo, startFlags)
                ?: return@runCatching false

            refs.intent.set(interceptor, hailIntent)
            refs.callingPid.setInt(interceptor, realCallingPid)
            refs.callingUid.setInt(interceptor, realCallingUid)
            refs.resolvedType.set(interceptor, null)
            refs.rInfo.set(interceptor, rInfo)
            refs.aInfo.set(interceptor, resolvedAInfo)
            true
        }.onFailure {
            log(Log.ERROR, TAG, "Failed to redirect suspended launch", it)
        }.getOrDefault(false)

        return if (redirected) true else chain.proceed()
    }

    private fun resolveHailIntent(supervisor: Any, intent: Intent, userId: Int): ResolveInfo? {
        // Use SYSTEM_UID as filterCallingUid so package visibility rules cannot hide Hail from callers.
        val methods = supervisor.javaClass.methods.filter { it.name == "resolveIntent" }
        methods.firstOrNull {
            val p = it.parameterTypes
            p.size == 6 && p[0] == Intent::class.java && p[3] == Long::class.javaPrimitiveType
        }?.let { return it.invoke(supervisor, intent, null, userId, 0L, Process.SYSTEM_UID, Process.myPid()) as? ResolveInfo }

        methods.firstOrNull {
            val p = it.parameterTypes
            p.size == 5 && p[0] == Intent::class.java && p[3] == Long::class.javaPrimitiveType
        }?.let { return it.invoke(supervisor, intent, null, userId, 0L, Process.SYSTEM_UID) as? ResolveInfo }

        methods.firstOrNull {
            val p = it.parameterTypes
            p.size == 5 && p[0] == Intent::class.java && p[3] == Int::class.javaPrimitiveType
        }?.let { return it.invoke(supervisor, intent, null, userId, 0, Process.SYSTEM_UID) as? ResolveInfo }

        methods.firstOrNull {
            val p = it.parameterTypes
            p.size == 4 && p[0] == Intent::class.java && p[3] == Int::class.javaPrimitiveType
        }?.let { return it.invoke(supervisor, intent, null, userId, 0) as? ResolveInfo }

        return null
    }

    private fun resolveHailActivity(
        supervisor: Any, intent: Intent, rInfo: ResolveInfo, startFlags: Int
    ): ActivityInfo? {
        val method = supervisor.javaClass.methods.firstOrNull {
            it.name == "resolveActivity" && it.parameterTypes.size == 4 &&
                it.parameterTypes[0] == Intent::class.java &&
                it.parameterTypes[1] == ResolveInfo::class.java
        } ?: return null
        return method.invoke(supervisor, intent, rInfo, startFlags, null) as? ActivityInfo
    }

    private class InterceptorRefs(cls: Class<*>) {
        val aInfo: Field = field(cls, "mAInfo")
        val intent: Field = field(cls, "mIntent")
        val rInfo: Field = field(cls, "mRInfo")
        val resolvedType: Field = field(cls, "mResolvedType")
        val callingPackage: Field = field(cls, "mCallingPackage")
        val callingPid: Field = field(cls, "mCallingPid")
        val callingUid: Field = field(cls, "mCallingUid")
        val realCallingPid: Field = field(cls, "mRealCallingPid")
        val realCallingUid: Field = field(cls, "mRealCallingUid")
        val userId: Field = field(cls, "mUserId")
        val startFlags: Field = field(cls, "mStartFlags")
        val supervisor: Field = field(cls, "mSupervisor")
        val createIntentSender: Method = cls.getDeclaredMethod(
            "createIntentSenderForOriginalIntent",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        ).apply { isAccessible = true }

        private fun field(cls: Class<*>, name: String): Field =
            cls.getDeclaredField(name).apply { isAccessible = true }
    }

    private fun hookProcessList(classLoader: ClassLoader) {
        runCatching {
            val processListClass = classLoader.loadClass("com.android.server.am.ProcessList")
            val processRecordClass = classLoader.loadClass("com.android.server.am.ProcessRecord")
            val processRecordInfoField = processRecordClass.getDeclaredField("info").apply { isAccessible = true }
            val pmLookup = SuspendedPackageLookup(classLoader)

            // Block any new process spawn (services, bindService, providers, broadcasts, jobs, alarms) while suspended.
            processListClass.declaredMethods.filter {
                it.name == "startProcessLocked" &&
                    it.returnType == processRecordClass &&
                    it.parameterTypes.size >= 2 &&
                    it.parameterTypes[1] == ApplicationInfo::class.java
            }.forEach { method ->
                hook(method).intercept { chain ->
                    val appInfo = chain.args.getOrNull(1) as? ApplicationInfo
                    if (appInfo != null && pmLookup.isBlockedSuspendedApp(appInfo)) return@intercept null
                    chain.proceed()
                }
            }

            // Also cover direct ProcessRecord restarts (e.g. sticky service restarts / on-hold processes).
            processListClass.declaredMethods.filter {
                it.name == "startProcessLocked" &&
                    it.returnType == Boolean::class.javaPrimitiveType &&
                    it.parameterTypes.size >= 6 &&
                    it.parameterTypes[0] == processRecordClass
            }.forEach { method ->
                hook(method).intercept { chain ->
                    val record = chain.args.getOrNull(0)
                    val appInfo = record?.let { runCatching { processRecordInfoField.get(it) as? ApplicationInfo }.getOrNull() }
                    if (appInfo != null && pmLookup.isBlockedSuspendedApp(appInfo)) return@intercept false
                    chain.proceed()
                }
            }

            // Deoptimize AMS / ProcessList wrapper methods so AOT inlining cannot skip our hooks.
            processListClass.declaredMethods
                .filter { it.name == "startProcessLocked" && it.parameterTypes.size <= 4 }
                .forEach { deoptimize(it) }
            runCatching {
                classLoader.loadClass("com.android.server.am.ActivityManagerService").declaredMethods
                    .filter { it.name == "startProcessLocked" }
                    .forEach { deoptimize(it) }
            }
        }.onFailure {
            log(Log.ERROR, TAG, "Failed to hook ProcessList.startProcessLocked", it)
        }
    }

    private class SuspendedPackageLookup(private val classLoader: ClassLoader) {
        @Volatile
        private var pmInternal: Any? = null
        @Volatile
        private var isSuspendedMethod: Method? = null

        fun isBlockedSuspendedApp(appInfo: ApplicationInfo): Boolean = runCatching {
            // Never block core system UIDs (< 10000) or Hail itself.
            if (appInfo.uid % PER_USER_RANGE < Process.FIRST_APPLICATION_UID) return false
            val pkg = appInfo.packageName ?: return false
            if (pkg == BuildConfig.APPLICATION_ID) return false

            val pmi = resolvePmInternal()
            val method = isSuspendedMethod
            if (pmi != null && method != null) {
                val token = Binder.clearCallingIdentity()
                return try {
                    method.invoke(pmi, pkg, appInfo.uid / PER_USER_RANGE) as? Boolean ?: false
                } finally {
                    Binder.restoreCallingIdentity(token)
                }
            }
            appInfo.flags and ApplicationInfo.FLAG_SUSPENDED != 0
        }.getOrDefault(false)

        private fun resolvePmInternal(): Any? {
            pmInternal?.let { return it }
            val localServices = classLoader.loadClass("com.android.server.LocalServices")
            val pmiClass = classLoader.loadClass("android.content.pm.PackageManagerInternal")
            val service = localServices.getMethod("getService", Class::class.java).invoke(null, pmiClass) ?: return null
            isSuspendedMethod = pmiClass.getMethod("isPackageSuspended", String::class.java, Int::class.javaPrimitiveType)
            pmInternal = service
            return service
        }

        private companion object {
            const val PER_USER_RANGE = 100000
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun hookLauncherApp() {
        hook(
            Activity::class.java.getMethod(
                "startActivityForResult", Intent::class.java, Int::class.java, Bundle::class.java
            )
        ).intercept { unsuspendBeforeLaunch(it) }
        hook(
            TileService::class.java.getMethod(
                "startActivityAndCollapse", Intent::class.java
            )
        ).intercept { unsuspendBeforeLaunch(it) }
        hook(
            ContextWrapper::class.java.getMethod(
                "startActivity", Intent::class.java
            )
        ).intercept { unsuspendBeforeLaunch(it) }
        hook(
            ContextWrapper::class.java.getMethod(
                "startActivity", Intent::class.java, Bundle::class.java
            )
        ).intercept { unsuspendBeforeLaunch(it) }
    }

    fun unsuspendBeforeLaunch(param: XposedInterface.Chain): Any {
        if (param.args.isNotEmpty() && param.args[0] != null) {
            val intent = param.args[0] as Intent
            var packageName = intent.getPackage()
            val component = intent.component
            if (packageName == null && component != null) {
                packageName = component.packageName
            }
            val context = param.thisObject as Context
            if (packageName != null && packageName != context.packageName && packageName != BuildConfig.APPLICATION_ID) {
                unsuspendApp(context, packageName)
            }
        }
        return param.proceed()
    }

    private fun unsuspendApp(context: Context, packageName: String) {
        val packageManager = context.packageManager
        val method = packageManager.javaClass.getMethod("isPackageSuspended", String::class.java)
        if (method.invoke(packageManager, packageName) as Boolean) {
            context.startActivity(HailApi.getIntentForPackage(HailApi.ACTION_UNFREEZE, packageName))

            /**
             * It took about 500 milliseconds from [Context.startActivity]
             * to start [com.aistra.hail.ui.api.ApiActivity] and successfully unfreeze.
             * We lack communication between applications, we can only wait.
             */
            Thread.sleep(300)
            repeat(6) {
                if (!(method.invoke(packageManager, packageName) as Boolean)) return@repeat
                Thread.sleep(75)
            }
        }
    }

    private companion object {
        const val TAG = "HailXposed"
    }
}
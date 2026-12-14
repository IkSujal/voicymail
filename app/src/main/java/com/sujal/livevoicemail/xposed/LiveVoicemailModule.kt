package com.sujal.livevoicemail.xposed

import android.content.*
import android.content.pm.PackageManager
import android.telecom.CallAudioState
import android.util.Log
import com.sujal.livevoicemail.*
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.ref.WeakReference
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BiPredicate
import java.util.function.Supplier
import kotlin.concurrent.thread

class LiveVoicemailModule : XposedModule() {
    private val tag = "LiveVoicemail"
    @Volatile private var controller = WeakReference<Any>(null)
    @Volatile private var manager = WeakReference<Any>(null)
    @Volatile private var current = WeakReference<Any>(null)
    private val registered = AtomicBoolean()

    private val watching = AtomicBoolean()
    private val permissions = AudioPermissionPolicy()

    // Never log from a permission callback. Even error reporting can re-enter
    // system services. Installation errors are reported independently per hook.
    private inline fun <T> safely(operation: String? = null, work: () -> T): T? =
        try { work() } catch (error: Throwable) {
            if (operation != null) runCatching { log(Log.ERROR, tag, "$operation failed", error) }
            null
        }

    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        safely("audio permission hooks") { hookAudio(param.classLoader) }
        safely("permission checks") { hookPermissionChecks(param.classLoader) }
        safely("CallsManager") { hookCallsManager(param.classLoader) }
        safely("voicemail controller") { hookController(param) }
        safely("setup log") { log(Log.INFO, tag, "Hook setup finished") }
    }

    // Only the override decision belongs inside safely. Never retry proceed()
    // if the original method or another module throws.
    private fun hookPermissionChecks(loader: ClassLoader) {
        val service = "com.android.server.permission.access.permission.PermissionService"
        val activity = "com.android.server.am.ActivityManagerService"
        val string = String::class.java
        val int = Integer.TYPE

        fun install(owner: String, name: String, vararg args: Class<*>,
                    grant: (XposedInterface.Chain) -> Boolean) {
            safely("hook $owner.$name") {
                val method = loader.loadClass(owner).getDeclaredMethod(name, *args)
                check(method.returnType == int)
                hook(method).intercept { chain ->
                    if (safely { grant(chain) } == true) PackageManager.PERMISSION_GRANTED
                    else chain.proceed()
                }
            }
        }
        install(service, "checkPermission", string, string, string, int) {
            permissions.grantsPackage(it.getArg(0) as? String, it.getArg(1) as? String)
        }
        install(service, "checkUidPermission", int, string, string) {
            permissions.grantsUid(it.getArg(0) as Int, it.getArg(1) as? String)
        }
        install(activity, "checkPermission", string, int, int) {
            permissions.grantsUid(it.getArg(2) as Int, it.getArg(0) as? String)
        }
    }

    // Vector loads these ROM-specific hidden classes only in system_server.
    @android.annotation.SuppressLint("PrivateApi")
    private fun hookAudio(loader: ClassLoader) {
        val provider = loader.loadClass("com.android.server.audio.AudioServerPermissionProvider")
        safely("hook audio permission predicate") {
            val constructor = provider.getDeclaredConstructor(
                Map::class.java, BiPredicate::class.java, Supplier::class.java
            )
            hook(constructor).intercept { chain ->
                val args = safely {
                    val copy = chain.args.toTypedArray()
                    @Suppress("UNCHECKED_CAST")
                    val original = copy[1] as BiPredicate<Int?, String?>
                    copy[1] = BiPredicate<Int?, String?> { uid, name ->
                        safely { uid != null && permissions.grantsUid(uid, name) } == true ||
                            original.test(uid, name)
                    }
                    copy
                }
                safely("read audio package snapshot") {
                    permissions.seedFromPackages(chain.getArg(0) as Map<*, *>)
                }
                val result = if (args != null) chain.proceed(args) else chain.proceed()
                safely("start audio package observer") {
                    val activityThread = loader.loadClass("android.app.ActivityThread")
                    val context = activityThread.getMethod("currentApplication").invoke(null) as? Context
                    if (context != null) watchPackage(context)
                }
                result
            }
        }
        safely("hook audio hasPermission") {
            val monitored = provider.getDeclaredField("MONITORED_PERMS").apply { isAccessible = true }
            val method = provider.getDeclaredMethod("hasPermission", Integer.TYPE, java.lang.Byte.TYPE)
            check(method.returnType == java.lang.Boolean.TYPE)
            hook(method).intercept { chain ->
                val grant = safely {
                    permissions.grantsAudio(chain.getArg(0) as Int, chain.getArg(1) as Byte,
                        monitored.get(null) as Array<*>)
                }
                if (grant == true) true else chain.proceed()
            }
        }
    }

    private fun watchPackage(context: Context) {
        if (!watching.compareAndSet(false, true)) return
        try {
            thread(name = "LiveVoicemail-packages") {
                safely("observe package") {
                    val filter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
                        addAction(Intent.ACTION_PACKAGE_REPLACED)
                        addAction(Intent.ACTION_PACKAGE_REMOVED)
                        addDataScheme("package")
                        addDataSchemeSpecificPart(APP_ID, android.os.PatternMatcher.PATTERN_LITERAL)
                    }
                    context.registerReceiver(object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            safely("update package identity") {
                                if (intent.data?.schemeSpecificPart != APP_ID) return
                                permissions.invalidate()
                                if (intent.action != Intent.ACTION_PACKAGE_REMOVED) {
                                    thread(name = "LiveVoicemail-uid") { refreshUid(context) }
                                }
                            }
                        }
                    }, filter, Context.RECEIVER_NOT_EXPORTED)
                    Unit
                } ?: run {
                    permissions.invalidate()
                    watching.set(false)
                    return@thread
                }
                refreshUid(context)
            }
        } catch (failure: Throwable) {
            watching.set(false)
            throw failure
        }
    }

    private fun refreshUid(context: Context) {
        safely("resolve package identity") {
            permissions.refresh {
                val pm = checkNotNull(context.packageManager)
                try {
                    pm.getPackageUid(APP_ID, 0)
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
            }
        }
    }

    private fun hookController(param: XposedModuleInterface.SystemServerStartingParam) {
        fun telecom(name: String) = param.classLoader.loadClass("com.android.server.telecom.$name")
        val type = safely("load LocalVoicemailController") { telecom("LocalVoicemailController") } ?: return
        val call = safely("load Call") { telecom("Call") } ?: return
        safely("hook getActiveLocalVoicemailService") {
            hook(type.getDeclaredMethod("getActiveLocalVoicemailService")).intercept { chain ->
                safely("service selection") {
                    controller = WeakReference(chain.thisObject)
                    if (getRemotePreferences(REMOTE_PREFS).getBoolean(ENABLED, true)) APP_ID else null
                } ?: chain.proceed()
            }
        }
        safely("hook getLocalVoicemailTimeout") {
            hook(type.getDeclaredMethod("getLocalVoicemailTimeout", call)).intercept { chain ->
                safely("timeout selection") {
                    controller = WeakReference(chain.thisObject)
                    current = WeakReference(chain.getArg(0))
                    val prefs = getRemotePreferences(REMOTE_PREFS)
                    if (prefs.getBoolean(ENABLED, true))
                        Duration.ofSeconds(prefs.getLong(TIMEOUT, 15L).coerceIn(3, 45))
                    else null
                } ?: chain.proceed()
            }
        }
    }

    @android.annotation.SuppressLint("PrivateApi")
    private fun hookCallsManager(loader: ClassLoader) {
        safely("find CallsManager constructors") {
            for (constructor in loader.loadClass("com.android.server.telecom.CallsManager").declaredConstructors) {
                safely("hook $constructor") {
                    hook(constructor).intercept { chain ->
                        val result = chain.proceed()
                        safely("register call controls") {
                            val calls = checkNotNull(chain.thisObject)
                            manager = WeakReference(calls)
                            val context = calls.field("mContext") as Context
                            safely("start Telecom package observer") { watchPackage(context) }
                            register(context)
                        }
                        result
                    }
                }
            }
        }
    }

    private fun register(context: Context) {
        if (!registered.compareAndSet(false, true)) return
        try {
            val filter = IntentFilter(ACTION_PICKUP_CALL).apply { addAction(ACTION_SEND_NOW) }
            context.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    safely("handle ${intent.action}") {
                        if (intent.`package` != "android" || sentFromPackage != APP_ID ||
                            sentFromUid != context.packageManager.getPackageUid(APP_ID, 0)) return@safely
                        val calls = checkNotNull(manager.get())
                        synchronized(checkNotNull(calls.field("mLock"))) {
                            val vm = controller.get() ?: calls.field("mLocalVoicemailController") ?: return@synchronized
                            if (handle(calls, vm, intent) && isOrderedBroadcast) resultCode = android.app.Activity.RESULT_OK
                        }
                    }
                }
            }, filter, CONTROL_PERMISSION, null, Context.RECEIVER_EXPORTED)
            log(Log.INFO, tag, "Call controls registered")
        } catch (failure: Throwable) {
            registered.set(false)
            throw failure
        }
    }

    private fun handle(calls: Any, vm: Any, intent: Intent): Boolean {
        // mCall is populated even while ringing. Recheck state under Telecom's lock.
        val tracked = vm.field("mCall") ?: return false
        when (intent.action) {
            ACTION_PICKUP_CALL -> {
                if (tracked.invokeMethod("getState") != 15 ||
                    tracked.invokeMethod("getId") != intent.getStringExtra(CALL_ID)) return false
                // ActionAnswerCall performs notifyLocalPickup once for origin 3.
                calls.invokeMethod("answerCall", tracked, 0, 3)
                safely("unmute") { calls.invokeMethod("mute", false) }
                safely("route to earpiece") {
                    val state = calls.invokeMethod("getAudioState") as? CallAudioState
                    val earpiece = CallAudioState.ROUTE_EARPIECE
                    if (state != null && state.supportedRouteMask and earpiece != 0 &&
                        (state.route == 0 || state.route == CallAudioState.ROUTE_SPEAKER)) {
                        calls.invokeMethod("setAudioRoute", 0, earpiece, null)
                    }
                }
                safely("show in-call UI") {
                    val controller = checkNotNull(calls.invokeMethod("getInCallController"))
                    controller.invokeMethod("bringToForeground", true, tracked.invokeMethod("getAssociatedUser"))
                }
                current.clear()
            }
            ACTION_SEND_NOW -> {
                val ringing = safely("getRingingOrSimulatedRingingCall") {
                    calls.invokeMethod("getRingingOrSimulatedRingingCall")
                } ?: current.get()
                if (ringing !== tracked || tracked.invokeMethod("getState") != 4 ||
                    !getRemotePreferences(REMOTE_PREFS).getBoolean(ENABLED, true)) return false
                // The controller's entry point cancels the scheduled timeout before answering.
                try {
                    vm.invokeMethod("sendCallToLocalVoicemail", tracked)
                } catch (_: NoSuchMethodException) {
                    log(Log.INFO, tag, "Using answerForLocalVoicemail directly")
                    vm.invokeMethod("answerForLocalVoicemail", tracked)
                }
            }
            else -> return false
        }
        return true
    }

    private fun Any.field(name: String): Any? =
        javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)

    private fun Any.invokeMethod(name: String, vararg args: Any?): Any? {
        val types = args.map {
            when (it) {
                is Int -> Integer.TYPE
                is Boolean -> java.lang.Boolean.TYPE
                null -> String::class.java
                else -> it.javaClass
            }
        }.toTypedArray()
        return javaClass.getDeclaredMethod(name, *types).apply { isAccessible = true }.invoke(this, *args)
    }
}

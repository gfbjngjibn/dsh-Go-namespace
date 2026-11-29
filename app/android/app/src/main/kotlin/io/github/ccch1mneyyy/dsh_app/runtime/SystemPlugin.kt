package io.github.ccch1mneyyy.dsh_app.runtime

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import kotlin.concurrent.thread

/**
 * Flutter bridge for the system container: MethodChannel `dsh/system` (Dart's
 * system_container_bridge.dart). Its status rides on `dsh/runtime`'s ([SystemEngine.status]).
 * Kept out of RuntimePlugin (upstream's).
 */
class SystemPlugin : FlutterPlugin, MethodChannel.MethodCallHandler {
    private lateinit var methods: MethodChannel
    private lateinit var appContext: Context
    private val main = Handler(Looper.getMainLooper())

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        appContext = binding.applicationContext
        methods = MethodChannel(binding.binaryMessenger, "dsh/system").also { it.setMethodCallHandler(this) }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        methods.setMethodCallHandler(null)
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        val engine = RuntimeController.get(appContext).systemEngine
        val enabled = call.argument<Boolean>("enabled") == true
        when (call.method) {
            // su and unshare probes, and a trial su under no-new-privs: seconds, never on the main thread.
            "check" -> thread(name = "dsh-system-check", isDaemon = true) {
                val items = runCatching { SystemCheck.run(appContext).map { it.toMap() } }
                main.post { items.fold({ result.success(it) }, { result.error("system_check_failed", it.message, null) }) }
            }
            "setEngine" -> settle(result, "launch_method_unavailable") { engine.setSystemEngine(enabled) }
            "setLanAccess" -> settle(result, "lan_access_unavailable") { engine.setLanAccess(enabled) }
            "setDockerTakeover" -> settle(result, "docker_takeover_unavailable") { engine.setDockerTakeover(enabled) }
            "action" -> engine.action(call.argument<String>("action") ?: "", call.argument<String>("name")) { error ->
                if (error == null) result.success(null) else result.error("system_container_failed", error.message, null)
            }
            "quit" -> {
                appContext.startActivity(QuitActivity.intent(appContext))
                result.success(null)
            }
            else -> result.notImplemented()
        }
    }

    /** A switch the controller refuses with an IllegalStateException (engine running, app being reset). */
    private fun settle(result: MethodChannel.Result, code: String, change: () -> Unit) {
        try {
            change()
            result.success(null)
        } catch (error: IllegalStateException) {
            result.error(code, error.message, null)
        }
    }
}

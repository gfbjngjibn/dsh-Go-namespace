package io.github.ccch1mneyyy.dsh_app.runtime

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import kotlin.concurrent.thread

/**
 * The system container as [RuntimeController]'s launch method: its switches, bringing the
 * container up before a launch, the fallback after a failed one, 引擎页's container controls
 * and 「退出 DSH Go（含容器）」. Kept out of RuntimeController (upstream's) so that merging
 * upstream meets only its construction and a few one-line calls there; [SystemExec] is the
 * same for DshProcess.
 */
internal class SystemEngine(
    private val app: Context,
    private val controller: RuntimeController,
    private val prefs: SharedPreferences,
    private val host: Host,
) {
    /** The controller's private state this reads, at the moment of use. */
    interface Host {
        val installer: RuntimeInstaller
        /** The engine process being started or running. */
        val engine: DshProcess?
        val resetting: Boolean
        /** The phone storage the last start asked for (before the permission check). */
        val phoneStorage: Boolean
        fun emitStatus()
        /** Under the controller's monitor, the failed process released: start again, with the next launch method. */
        fun restartNext()
        fun flushLogs()
    }

    private val main = Handler(Looper.getMainLooper())
    /** The system image this APK carries (null: none for this ABI). */
    private val image: SystemContainer.Image? by lazy { SystemContainer.bundled(app) }
    /** A system container install, start, stop or delete is under way. */
    @Volatile private var busy = false
    /** One container start, stop or delete at a time (engine launches and 引擎页's controls). */
    private val lock = Any()

    private fun log(line: String) = controller.note(line)

    fun preference() = SystemContainer.Preference(
        saved = prefs.getBoolean(K_SYSTEM_ENGINE, false),
        failedRuntime = prefs.getString(K_SYSTEM_FAILED, null),
        runtime = runCatching { controller.manifest.runtimeVersion }.getOrNull(),
    )

    /** [RuntimeController.status]'s system container fields. */
    fun status(): Array<Pair<String, Any?>> {
        val preference = preference()
        return arrayOf(
            "systemEngineEnabled" to preference.requested,
            "systemEngineFailed" to preference.failed,
            "systemEngineActive" to (host.engine?.executionMode == "system"),
            "systemImage" to image?.version,
            "systemImageInstalled" to SystemContainer.installedVersion(app),
            "systemContainerRunning" to SystemContainer.running(app),
            "dockerTakeover" to dockerTakeover(),
            "lanAccess" to lanAccess(),
            "systemContainerBusy" to busy,
            "systemStorage" to SystemContainer.storageUse(app)?.let { (ceiling, used) -> mapOf("ceiling" to ceiling, "used" to used) },
            "systemBackups" to backups(),
        )
    }

    /**
     * Whether the app owns the container's Docker configuration (daemon.json). Read before
     * every container start; flipping it changes the start signature, so the next engine start
     * restarts the container and Docker picks the new configuration up. On by default: without
     * it Docker cannot use its default bridge in the container.
     */
    private fun dockerTakeover(): Boolean = prefs.getBoolean(K_DOCKER_TAKEOVER, true)

    /** No engine-stop requirement: the value applies on the next container start. */
    fun setDockerTakeover(enabled: Boolean) = synchronized(controller) {
        check(!host.resetting) { "the app is being reset" }
        prefs.edit().putBoolean(K_DOCKER_TAKEOVER, enabled).apply()
        host.emitStatus()
    }

    /** Wildcard published TCP ports only. The old routed-subnet preference cannot authorize a host bind. */
    private fun lanAccess(): Boolean = prefs.getBoolean(K_LAN_ACCESS, false)

    /** Applies at once to a running container (the network service polls the flag). */
    fun setLanAccess(enabled: Boolean) = synchronized(controller) {
        check(!host.resetting) { "the app is being reset" }
        SystemContainer.setLanAccess(app, enabled)
        prefs.edit().putBoolean(K_LAN_ACCESS, enabled).apply()
        log("[dsh-app] LAN access to the system container ${if (enabled) "on" else "off"}")
        host.emitStatus()
    }

    /** The engine in the system container, off by default; like Direct, an explicit choice forgets an earlier failure. */
    fun setSystemEngine(enabled: Boolean) = synchronized(controller) {
        val phase = controller.phase
        check(host.engine == null && phase !in ENGINE_BUSY && !host.resetting) { "stop the engine before changing its launch method" }
        check(!enabled || image != null) { "this build carries no system container" }
        prefs.edit().putBoolean(K_SYSTEM_ENGINE, enabled).remove(K_SYSTEM_FAILED).apply()
        host.emitStatus()
    }

    /**
     * The start worker's first step for a launch ([owned]: it still owns its generation). With
     * the engine to run in the system container, brings the container up (unpacking its image on
     * first use) before the launch is published: `process` stays null meanwhile, so a stop then
     * is finished by the stop's own queued task, and the publish refuses a stopped launch. It
     * also comes before the phone bridge, whose Unix socket `dshns exec` then offers to container root.
     * Returns this launch's choice, or null when the container did not come up: the next launch
     * method has taken over then (unless a stop came in), and the caller has nothing to publish.
     */
    fun beforeLaunch(safe: Boolean, storage: Boolean, owned: () -> Boolean): SystemContainer.Preference? {
        val preference = preference()
        // Every launch method uses /root, which a backup reads and a restore replaces: a launch
        // asked for during one waits for it (the container's own start takes the lock below).
        if (!preference.requested || safe || !owned()) return synchronized(lock) { preference }
        val error = runCatching { synchronized(lock) { prepare(if (storage) PhoneStorage.binds() else emptyList()) } }
            .exceptionOrNull() ?: return preference
        synchronized(controller) { if (owned()) launchFailed(error.message ?: "container start") }
        return null
    }

    /**
     * Under the controller's monitor, the failed process released: the system container launch
     * failed with this runtime, so the next method from now on, until the user turns it on again.
     */
    fun launchFailed(why: String) {
        prefs.edit().putString(K_SYSTEM_FAILED, controller.manifest.runtimeVersion).apply()
        log("[dsh-app] system container launch failed ($why); starting again with the next launch method")
        host.restartNext()
    }

    /**
     * Unpacks the system image on first use and starts the container, or restarts it onto
     * this runtime's binds. Blocking: the worker, or a container action's thread.
     */
    private fun prepare(storage: List<String>) {
        val image = image ?: error("this build carries no system container")
        busy = true
        host.emitStatus()
        try {
            if (SystemContainer.installedVersion(app) == null) {
                log("[dsh-app] unpacking system container image ${image.version}")
                var shown = -1L
                SystemContainer.install(app, image, { done, total ->
                    val tenth = if (total > 0) done * 10 / total else -1
                    if (tenth != shown) {
                        shown = tenth
                        log("[dsh-app] system container image: ${tenth * 10}%")
                    }
                }, ::log)
            }
            val takeover = dockerTakeover()
            if (takeover) SystemContainer.takeoverDocker(app, ::log) else SystemContainer.releaseDocker(app, ::log)
            SystemContainer.followTimezone(app, ::log)
            // The flag lives in the state dir, which deleting the container removes: the pref is the truth.
            SystemContainer.setLanAccess(app, lanAccess())
            // The only shared path the runtime does not ship: the guest overlays create it after
            // this start (and 引擎页's start writes none). dshns skips a missing bind, and a
            // running container keeps its binds until it restarts.
            File(host.installer.rootfs, "opt/dsh-app").mkdirs()
            val args = SystemContainer.startArgs(SystemContainer.layout(app), host.installer.rootfs, storage, android.os.Process.myUid(),
                android.system.Os.getgid(), SystemContainer.supplementaryGroups())
            SystemContainer.start(app, args, controller.manifest.runtimeVersion, image.launcher, takeover, ::log)
        } finally {
            busy = false
            host.emitStatus()
        }
    }

    /** Whether the running engine's guest is the system container (GuestFiles maps its paths there). */
    fun engineInside(): Boolean = host.engine?.system == true

    /** Backups on the phone's storage, when the app may read it; newest first. */
    private fun backups(): List<Map<String, Any>>? =
        if (image == null || !PhoneStorage.isGranted(app)) null
        else runCatching { SystemContainer.backups().map { mapOf("name" to it.name, "bytes" to it.bytes, "modified" to it.modified) } }.getOrNull()

    /**
     * 引擎页's system container controls: "start", "stop", "delete", "grow" (the storage's
     * ceiling), "backup" or "restore" ([name]: a backup). All but start and grow wait for an
     * engine that runs in it to be stopped first; backup stops the container, restore replaces
     * it. [onDone] runs on the main thread.
     */
    fun action(action: String, name: String? = null, onDone: (Throwable?) -> Unit) {
        thread(name = "dsh-system", isDaemon = true) {
            val result = runCatching {
                synchronized(lock) {
                    // SAF maintenance owns the shared /root and runtime binds until it closes.
                    if (action == "start" || action == "backup" || action == "restore") {
                        check(!controller.rootMaintenanceBlocksRuntime()) { "turn off rootfs maintenance first" }
                    }
                    if (action == "start") {
                        check(host.installer.isCurrent()) { "runtime not installed" }
                        val storage = host.phoneStorage && PhoneStorage.isGranted(app)
                        prepare(if (storage) PhoneStorage.binds() else emptyList())
                        return@synchronized
                    }
                    check(action == "grow" || !engineInside()) { "stop the engine first: it runs in the system container" }
                    if (action == "backup" || action == "restore") {
                        check(host.engine == null && controller.phase !in ENGINE_BUSY) {
                            "stop the engine first: every launch method uses /root, which a backup reads and a restore replaces"
                        }
                    }
                    busy = true
                    host.emitStatus()
                    try {
                        val uid = android.os.Process.myUid()
                        val gid = android.system.Os.getgid()
                        when (action) {
                            "stop" -> check(SystemContainer.stop(app, ::log)) { "system container did not stop" }
                            "delete" -> SystemContainer.remove(app, ::log)
                            "grow" -> SystemContainer.grow(app, ::log)
                            "backup" -> {
                                check(PhoneStorage.isGranted(app)) { "backups need 「访问手机文件」" }
                                check(SystemContainer.stopIfRunning(app, ::log)) { "system container did not stop" }
                                SystemContainer.backup(app, host.installer.rootfs, uid, gid, SystemContainer.supplementaryGroups(), ::log)
                            }
                            "restore" -> {
                                check(PhoneStorage.isGranted(app)) { "backups need 「访问手机文件」" }
                                check(host.installer.isCurrent()) { "runtime not installed" }
                                val image = image ?: error("this build carries no system container")
                                SystemContainer.restore(app, image, name ?: error("no backup named"), host.installer.rootfs, uid, gid,
                                    SystemContainer.supplementaryGroups(), ::log)
                            }
                            else -> error("unknown system container action $action")
                        }
                    } finally {
                        busy = false
                        host.emitStatus()
                    }
                }
            }.exceptionOrNull()
            result?.let { log("[dsh-app] system container $action failed: ${it.message}") }
            main.post { onDone(result) }
        }
    }

    /**
     * 「退出 DSH Go（含容器）」's work: stop the engine, wait for it, shut the system container
     * down (systemd's own shutdown, cut short after a minute). [onDone] gets whether the
     * container is down; the caller then ends the app.
     */
    fun quit(onDone: (Boolean) -> Unit) {
        runCatching { controller.stop() }
        thread(name = "dsh-quit", isDaemon = true) {
            val deadline = SystemClock.elapsedRealtime() + 20_000
            while ((host.engine != null || controller.phase in ENGINE_MOVING) && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(200)
            }
            val down = synchronized(lock) { SystemContainer.stopIfRunning(app, ::log) }
            host.flushLogs()
            main.post { onDone(down) }
        }
    }

    /** Before reset or rootfs maintenance: the container's /root and DSH layer are binds into it. */
    fun stopForRootChange() = synchronized(lock) {
        check(SystemContainer.stopIfRunning(app, ::log)) { "system container did not stop" }
    }

    private companion object {
        val ENGINE_MOVING = setOf(RuntimeController.Phase.STARTING, RuntimeController.Phase.STOPPING)
        val ENGINE_BUSY = ENGINE_MOVING + setOf(RuntimeController.Phase.RUNNING, RuntimeController.Phase.INSTALLING)
        const val K_SYSTEM_ENGINE = "systemEngine"
        const val K_DOCKER_TAKEOVER = "dockerTakeover"
        const val K_LAN_ACCESS = "systemPublishedTcpAccess"
        /** Runtime version the system container launch failed with; the next method until it changes or the user retries. */
        const val K_SYSTEM_FAILED = "systemEngineFailedRuntime"
    }
}

/**
 * DshProcess's part of a launch in the system container: one engine run by `dshns exec` in
 * the running container. It is stopped by closing the launcher's stdin, never by our signals
 * (the launcher runs as root in the root manager's domain, out of the app's reach).
 */
internal class SystemExec(private val listener: DshProcess.Listener) {
    /** Host PID of the engine in the system container, as `dshns exec` reported it. */
    @Volatile private var pid: Int? = null

    /** What the launch log shows: a root launch is one su -c string, so the guest argv, one value at a time. */
    fun shown(argv: List<String>): List<String> = listOf("su --ksu-no-new-privs -c dshns exec") + argv

    /** One line of the launcher's output. */
    fun line(line: String) {
        if (pid == null) SystemContainer.execPid(line)?.let { pid = it }
    }

    /**
     * Closing its stdin asks the launcher to stop the guest (SIGTERM, then SIGKILL after 5 s).
     * Only if it does not exit is the process it reported killed through su.
     */
    fun stop(p: Process) {
        try {
            runCatching { p.outputStream.close() }
            val deadline = System.nanoTime() + 8_000_000_000L
            while (p.isAlive && System.nanoTime() < deadline) Thread.sleep(100)
            val guest = pid
            if (p.isAlive && guest != null) {
                listener.onLog("[dsh-app] root launcher still running; killing its guest $guest through su", "system")
                RootShell.run(listOf("/system/bin/su", "-c", "kill -KILL $guest"), timeoutMs = 10_000)
            }
        } finally {
            p.waitFor()
        }
    }

    companion object {
        /** [preference] asks for this launch in the system container: safe mode stays on proot, like Direct does. */
        fun wanted(preference: SystemContainer.Preference?, safe: Boolean): Boolean = preference?.requested == true && !safe

        /** The launch's fallback reason when Direct's own left none. */
        fun fallbackReason(preference: SystemContainer.Preference?, safe: Boolean): String? = when {
            preference == null -> null
            preference.requested && safe -> "safeRecovery"
            preference.saved && preference.failed -> SystemContainer.FAILED
            else -> null
        }
    }
}

package io.github.ccch1mneyyy.dsh_app.runtime

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the system container launch changes in upstream's classes (kept apart from their own tests). */
class SystemModeTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun aSystemContainerLauncherFailureIsALaunchFailureOnlyForThatLaunch() {
        val tail = listOf("[dsh-app] launch method: system", "[dshns] container is not running")
        val failed = CrashClassifier.classify(125, null, 1L, 1L, tail, false, systemEngine = true)
        assertTrue(SafePolicy.directLaunchFailed(failed, true))
        assertNotEquals(FailureKind.LAUNCH_FAILED, CrashClassifier.classify(125, null, 1L, 1L, tail, false).kind)
        // The launcher's own PID note is not a failure.
        val note = CrashClassifier.classify(1, null, 1L, 1L, listOf("[dshns] exec pid=42"), false, systemEngine = true)
        assertNotEquals(FailureKind.LAUNCH_FAILED, note.kind)
    }

    @Test fun theRelaysForwardingNoteIsNotALaunchFailure() {
        // dshns exec --forward prints it on every launch, before the guest runs.
        val forwarding = "[dshns] [net] forwarding 127.0.0.1:3080 into the container"
        val quiet = CrashClassifier.classify(1, null, 1L, 1L, listOf(forwarding, "[dshns] exec pid=42"), false, systemEngine = true)
        assertNotEquals(FailureKind.LAUNCH_FAILED, quiet.kind)
        // The launcher's real failure line after it is the evidence, and the summary names it.
        val failed = CrashClassifier.classify(127, null, 1L, 1L,
            listOf(forwarding, "[dshns] exec pid=42", "[dshns] exec /usr/bin/env: No such file or directory"), false, systemEngine = true)
        assertEquals(FailureKind.LAUNCH_FAILED, failed.kind)
        assertTrue(failed.summary!!.contains("exec /usr/bin/env"))
    }

    @Test fun theSystemContainerKeepsTheSandboxAndWarnsAgainstShuttingItDown() {
        val root = temporary.newFolder()
        val file = File(root, "root/.dsh/AGENTS.md")
        GuestSetup.writeAgentsMd(root, phoneStorage = false)
        val proot = file.readText()
        assertTrue(proot.contains("一定会被拒绝") && proot.contains("danger-full-access"))
        GuestSetup.writeAgentsMd(root, phoneStorage = false, systemSandbox = SystemContainer.Sandbox.LANDLOCK)
        val system = file.readText()
        assertTrue(system.contains("系统容器里") && system.contains("沙箱可用（Landlock）"))
        assertFalse(system.contains("一定会被拒绝") || system.contains("danger-full-access") || system.contains("proot，免 Root"))
        assertTrue(system.contains("apt-get install -y <包名>`（需要联网）。装的软件只在系统容器里"))
        assertTrue(system.contains("\n- 不要执行 `reboot`"))
        assertTrue(system.contains("\n- 容器工具：Docker") && system.contains("与 Android 共用网络") && system.contains("127.0.0.1:端口") && system.contains("`/home` 也在这块存储上"))
        assertTrue(system.contains("\n- `/dev/fuse` 和 `/dev/net/tun` 可用"))
        assertTrue(system.contains("\n- 某个程序拒绝以 root 运行时") && system.contains("`su - ubuntu -c '命令'`"))
        assertFalse(proot.contains("su - ubuntu"))
        assertFalse(system.contains("--network host"))
        assertFalse(system.contains("10.213.0.2") || system.contains("跑不起容器"))
        GuestSetup.writeAgentsMd(root, phoneStorage = false)
        assertEquals(proot, file.readText())
    }

    @Test fun systemBriefingTracksTheRunnerAndDoesNotAssumeLandlockOnFailure() {
        val root = temporary.newFolder()
        val file = File(root, "root/.dsh/AGENTS.md")
        fun briefing(status: String, exit: Int? = 0): String {
            val sandbox = SystemContainer.sandboxResult(listOf("[dshns] exec pid=5", "dsh-sandbox=$status"), exit)
            GuestSetup.writeAgentsMd(root, phoneStorage = false, systemSandbox = sandbox)
            return file.readText().also { assertFalse(it.contains("一定会被拒绝")) }
        }
        assertTrue(briefing("bwrap").contains("沙箱可用（bubblewrap）"))
        assertTrue(briefing("full").contains("沙箱可用（Landlock）"))
        assertTrue(briefing("partial").contains("部分文件系统限制"))
        val unavailable = briefing("unusable")
        assertTrue(unavailable.contains("命令沙箱不可用") && unavailable.contains("danger-full-access"))
        assertFalse(unavailable.contains("沙箱可用"))
        assertTrue(briefing("full", null).contains("SANDBOX_UNAVAILABLE"))
        assertTrue(briefing("unexpected").contains("状态未知"))
    }

    @Test fun everyUserCanReadResolvConfEvenWhenItWasOwnerOnly() {
        // The system container's own users (apt's _apt) resolve through this file.
        val servers = listOf("1.1.1.1", "223.5.5.5")
        val replace = { from: String, to: String ->
            Files.move(File(from).toPath(), File(to).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            Unit
        }
        val root = temporary.newFolder()
        val file = File(root, "etc/resolv.conf").apply { parentFile!!.mkdirs(); writeText("old configuration\n") }
        Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
        GuestSetup.writeResolvConf(root, servers, replace)
        assertTrue(Files.getPosixFilePermissions(file.toPath()).contains(PosixFilePermission.OTHERS_READ))
        val fresh = temporary.newFolder()
        GuestSetup.writeResolvConf(fresh, servers, replace)
        assertTrue(Files.getPosixFilePermissions(File(fresh, "etc/resolv.conf").toPath()).contains(PosixFilePermission.OTHERS_READ))
    }
}

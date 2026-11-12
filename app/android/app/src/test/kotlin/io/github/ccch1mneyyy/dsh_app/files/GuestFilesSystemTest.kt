package io.github.ccch1mneyyy.dsh_app.files

import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** System container: its rootfs is the guest root; only SystemContainer.SHARED is PRoot's. */
class GuestFilesSystemTest {
    @get:Rule val temp = TemporaryFolder()
    private val root: File get() = File(temp.root, "rootfs").apply { mkdirs() }
    private val phone: File get() = File(temp.root, "phone").apply { mkdirs() }

    private val proot = File("/data/user/0/app/files/runtime/rootfs")
    private val system = File("/data/user/0/app/files/system/rootfs")

    private fun host(path: String, system: File?) =
        GuestFiles.hostOf(proot, path.split('/').filter { it.isNotEmpty() }, "/storage/emulated/0", system).path

    @Test fun underProotEverythingIsInItsRootfs() {
        assertEquals("$proot/srv/report.pdf", host("/srv/report.pdf", null))
        assertEquals("$proot/root/workspace/a.md", host("/root/workspace/a.md", null))
    }

    @Test fun inTheSystemContainerOnlyTheSharedPathsAreProots() {
        assertEquals("$proot/root/workspace/a.md", host("/root/workspace/a.md", system))
        assertEquals("$proot/opt/dsh/x", host("/opt/dsh/x", system))
        assertEquals("$proot/usr/local/bin/dsh", host("/usr/local/bin/dsh", system))
        assertEquals("$system/srv/report.pdf", host("/srv/report.pdf", system))
        assertEquals("$system/tmp/out.png", host("/tmp/out.png", system))
        assertEquals("$system/rootfile", host("/rootfile", system))
        assertEquals("$system/opt/other/x", host("/opt/other/x", system))
    }

    @Test fun inTheSystemContainerL2sLinksInSharedRootStillResolveInProotsRootfs() {
        val container = File(temp.root, "system").apply { mkdirs() }
        val actual = File(root, "root/.l2s/slot.0001").apply { parentFile.mkdirs(); writeText("image bytes") }
        val name = File(root, "root/workspace/image.png").apply { parentFile.mkdirs() }
        Files.createSymbolicLink(name.toPath(), Paths.get(actual.absolutePath))
        val report = File(container, "srv/report.pdf").apply { parentFile.mkdirs(); writeText("container file") }

        assertEquals(actual.canonicalFile, GuestFiles.resolve(root, "/root/workspace/image.png", phone.absolutePath, container)?.canonicalFile)
        assertEquals(report.canonicalFile, GuestFiles.resolve(root, "/srv/report.pdf", phone.absolutePath, container)?.canonicalFile)
        assertNull(GuestFiles.resolve(root, "/srv/report.pdf", phone.absolutePath))
    }
}

package com.yuguang.lumo

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.ArtifactRepositoryImpl
import com.yuguang.lumo.data.IncomingShare
import com.yuguang.lumo.data.IncomingShareBus
import com.yuguang.lumo.data.local.AppDatabase
import com.yuguang.lumo.domain.artifact.ArtifactKind
import com.yuguang.lumo.ui.artifact.ArtifactProgressStore
import com.yuguang.lumo.ui.artifact.ArtifactRules
import com.yuguang.lumo.ui.artifact.ArtifactShortcut
import com.yuguang.lumo.ui.artifact.MarkFiles
import com.yuguang.lumo.ui.artifact.MarkOwner
import com.yuguang.lumo.ui.artifact.ReadingMark
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ArtifactProgressStoreTest {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(real.cacheDir, "marks-test-" + UUID.randomUUID())
    private val isolated = object : ContextWrapper(real) {
        override fun getNoBackupFilesDir() = folder
        // Tests must never change a real launcher icon.
        override fun getSystemService(name: String): Any? =
            if (name == Context.SHORTCUT_SERVICE) null else super.getSystemService(name)
    }
    private val db = Room.inMemoryDatabaseBuilder(real, AppDatabase::class.java).build()
    private val repo = ArtifactRepositoryImpl(db.artifactDao())
    private val store = ArtifactProgressStore(isolated, repo)
    private val mark = ReadingMark("仅测试", 600)

    @After fun close() {
        db.close()
        folder.deleteRecursively()
    }

    @Test fun pinCarriesOnlyTheOwnedLocalIdAndNoGrants() {
        val intent = ArtifactShortcut.intent(real, 50L)
        assertEquals(ComponentName(real, MainActivity::class.java), intent.component)
        assertEquals(setOf(IncomingShareBus.EXTRA_ARTIFACT_ID), intent.extras!!.keySet())
        assertNull(intent.data)
        assertNull(intent.clipData)
        assertEquals(0, intent.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        val bus = IncomingShareBus(real)
        bus.accept(intent)
        assertEquals(IncomingShare.OpenArtifact(50L), bus.consume())
        assertNull(bus.consume())
        bus.accept(Intent(intent).putExtra(IncomingShareBus.EXTRA_ARTIFACT_ID, -1L))
        assertNull(bus.consume())
    }

    @Test fun savedMarksAreScopedAndDeletedRowsCannotBeResurrected() = runBlocking {
        val a = repo.save("A", ArtifactKind.HTML, "<div>one</div>")
        val b = repo.save("B", ArtifactKind.HTML, "<div>two</div>")
        val first = MarkOwner(a, repo.get(a)!!.createdAt)
        val other = MarkOwner(b, repo.get(b)!!.createdAt)
        assertTrue(store.save(first, mark))
        assertNull(store.load(other))
        assertEquals(mark, ArtifactProgressStore(isolated, repo).load(first))
        repo.rename(a, "renamed")
        assertEquals(mark, store.load(first))
        assertTrue(store.save(other, mark.copy(note = "B")))
        store.deleteArtifact(a)
        assertNull(store.load(first))
        assertNull(repo.get(a))
        assertTrue(runCatching { store.save(first, mark) }.isFailure)
        assertEquals("B", store.load(other)?.note)
        store.clear(other)
        assertNull(store.load(other))
        assertEquals("B", repo.get(b)?.title)
    }

    @Test fun quotaPreservesExistingMarksAndAllowsReplacementAndExplicitClear() {
        val files = MarkFiles(folder)
        repeat(ArtifactRules.MAX_MARKS) { index ->
            assertTrue(files.save(MarkOwner(index + 1L, 3), mark))
        }
        val extra = MarkOwner(5000L, 3)
        assertFalse(files.save(extra, mark))
        val first = MarkOwner(1L, 3)
        val next = mark.copy(scrollY = 9000)
        assertTrue(files.save(first, next))
        assertEquals(next, MarkFiles(folder).load(first))
        assertTrue(runCatching { files.load(first.copy(createdAt = 4)) }.isFailure)
        files.clear(first.id)
        assertTrue(files.save(extra, mark))
        files.clearAll()
        assertNull(files.load(extra))
        assertNull(files.load(first))
    }

    @Test fun corruptFilesAreBoundedAndCanBeClearedWithoutReadingTheirBody() {
        val owner = MarkOwner(5L, 77L)
        val files = MarkFiles(folder)
        assertTrue(files.save(owner, mark))
        File(folder, "5.mark").writeBytes(ByteArray(ArtifactRules.MAX_BYTES + 1))
        assertTrue(runCatching { files.load(owner) }.isFailure)
        files.clear(owner.id)
        assertNull(files.load(owner))
    }
}

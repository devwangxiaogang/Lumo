package com.yuguang.lumo.ui.artifact

import android.content.Context
import android.util.AtomicFile
import com.yuguang.lumo.domain.ArtifactRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** No WebView API is involved. Each mark belongs to one local artifact and never joins backups. */
@Singleton
class ArtifactProgressStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val artifacts: ArtifactRepository,
) {
    private val gate = Mutex()
    private val marks by lazy { MarkFiles(File(context.noBackupFilesDir, "workshop-marks-v1")) }

    internal suspend fun load(owner: MarkOwner): ReadingMark? = withContext(Dispatchers.IO) {
        gate.withLock { marks.load(owner) }
    }

    internal suspend fun save(owner: MarkOwner, mark: ReadingMark): Boolean = withContext(Dispatchers.IO) {
        gate.withLock {
            // Serialize the existence check and write with removal. A stale editor cannot resurrect a mark.
            check(artifacts.get(owner.id)?.createdAt == owner.createdAt)
            marks.save(owner, mark)
        }
    }

    internal suspend fun clear(owner: MarkOwner) = withContext(Dispatchers.IO) {
        gate.withLock { marks.clear(owner.id) }
    }

    internal suspend fun clearAll() = withContext(Dispatchers.IO) {
        gate.withLock { marks.clearAll() }
    }

    internal suspend fun deleteArtifact(id: Long) = withContext(Dispatchers.IO) {
        gate.withLock {
            // Remove the private note first. On file errors retain the row so clearing can be retried.
            marks.clear(id)
            artifacts.delete(id)
            withContext(NonCancellable) { ArtifactShortcut.disable(context, id) }
        }
    }
}

/** Caller holds the store mutex. Fixed numeric filenames never contain user strings. */
internal class MarkFiles(private val dir: File) {
    private fun file(id: Long): AtomicFile {
        require(id > 0L)
        return AtomicFile(File(dir, "$id.mark"))
    }

    private fun ids(): Set<Long> {
        if (!dir.exists()) return emptySet()
        val files = dir.list() ?: throw IOException("Cannot list marks")
        return files.mapNotNull { name ->
            marker.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull()
        }.toSet()
    }

    fun load(owner: MarkOwner): ReadingMark? {
        val stream = try {
            file(owner.id).openRead()
        } catch (_: FileNotFoundException) {
            return null
        }
        return stream.use {
            if (it.channel.size() !in 1L..ArtifactRules.MAX_BYTES.toLong()) throw IOException("Invalid mark size")
            ArtifactRules.decode(owner, it.readBytes()) ?: throw IOException("Invalid mark")
        }
    }

    fun save(owner: MarkOwner, mark: ReadingMark): Boolean {
        val encoded = ArtifactRules.encode(owner, mark)
        val existing = ids()
        if (owner.id !in existing && existing.size >= ArtifactRules.MAX_MARKS) return false
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot prepare marks")
        val target = file(owner.id)
        val stream = target.startWrite()
        try {
            stream.write(encoded)
            target.finishWrite(stream)
        } catch (err: Exception) {
            target.failWrite(stream)
            throw err
        }
        if (load(owner) != mark) throw IOException("Mark verification failed")
        return true
    }

    fun clear(id: Long) {
        file(id).delete()
        if (id in ids()) throw IOException("Cannot clear mark")
    }

    fun clearAll() {
        ids().forEach { file(it).delete() }
        if (ids().isNotEmpty()) throw IOException("Cannot clear marks")
    }

    private companion object { val marker = Regex("""([1-9]\d*)\.mark(?:\.bak|\.new)?""") }
}

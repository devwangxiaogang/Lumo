package com.yuguang.lumo.ui.artifact

import com.yuguang.lumo.domain.artifact.Artifact
import com.yuguang.lumo.domain.artifact.ArtifactExtractor
import com.yuguang.lumo.domain.artifact.ArtifactKind
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Local identifiers and inert data only. Nothing here is serialized into the HTML. */
internal data class MarkOwner(val id: Long, val createdAt: Long) {
    init { require(id > 0) }
}

internal data class ReadingMark(val note: String, val scrollY: Int)

internal object ArtifactRules {
    const val NOTE_CHARS = 500
    const val MAX_SCROLL = 2_000_000
    const val MAX_MARKS = 64
    const val MAX_BYTES = 2_048
    private const val FORMAT = 1
    private val diagram = Regex("""^(flowchart|graph|sequenceDiagram|pie|mindmap)\b""", RegexOption.IGNORE_CASE)

    fun canPin(item: Artifact): Boolean {
        if (item.id <= 0L || item.code.isBlank()) return false
        val source = item.code
        return when (item.kind) {
            ArtifactKind.HTML -> ArtifactExtractor.detectKind("artifact", source) == ArtifactKind.HTML
            ArtifactKind.SVG -> ArtifactExtractor.detectKind("svg", source) == ArtifactKind.SVG
            ArtifactKind.MERMAID -> {
                val head = source.lineSequence().map { it.trim() }
                    .firstOrNull { it.isNotEmpty() && !it.startsWith("%%") } ?: return false
                diagram.containsMatchIn(head)
            }
        }
    }

    fun shortcutId(id: Long): String {
        require(id > 0L)
        return "lumo_artifact_$id"
    }

    fun label(item: Artifact, length: Int): String {
        val clean = item.title.replace(Regex("""[\p{Cc}\u202a-\u202e\u2066-\u2069]+"""), " ")
            .trim().ifBlank { item.kind.wire }
        return clean.take(clean.offsetByCodePoints(0, minOf(length, clean.codePointCount(0, clean.length))))
    }

    /** Modified UTF-8 uses at most 3 bytes per UTF-16 unit. Never store source, a URL or a script. */
    fun encode(owner: MarkOwner, mark: ReadingMark): ByteArray {
        require(mark.note.length <= NOTE_CHARS && mark.scrollY in 0..MAX_SCROLL)
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use {
            it.writeInt(FORMAT)
            it.writeLong(owner.id)
            it.writeLong(owner.createdAt)
            it.writeInt(mark.scrollY)
            it.writeUTF(mark.note)
        }
        return out.toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    fun decode(owner: MarkOwner, bytes: ByteArray): ReadingMark? {
        if (bytes.size !in 1..MAX_BYTES) return null
        return runCatching {
            DataInputStream(ByteArrayInputStream(bytes)).use { stream ->
                if (stream.readInt() != FORMAT || stream.readLong() != owner.id ||
                    stream.readLong() != owner.createdAt
                ) return null
                val y = stream.readInt()
                val text = stream.readUTF()
                if (stream.available() != 0 || y !in 0..MAX_SCROLL || text.length > NOTE_CHARS) null
                else ReadingMark(text, y)
            }
        }.getOrNull()
    }
}

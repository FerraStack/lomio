package dev.lomio.llama

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit

/**
 * Where llama.cpp looks for the other parts of a split model: it reads `split.count` from the first
 * file and opens `<name before "-00001-of-0000N.gguf">-0000K-of-0000N.gguf` for each part
 * (`llama_split_path`), whatever else sits in the folder.
 */
object GgufSplit {
  private val FIRST = Regex("-00001-of-(\\d{5})\\.gguf$")

  /** Every part of a model of [splitCount] parts whose first part is [first], in order; null if [first]'s name doesn't fit. */
  fun parts(first: File, splitCount: Int): List<File>? {
    if (splitCount <= 1) return listOf(first)
    val m = FIRST.find(first.name) ?: return null
    if (m.groupValues[1].toInt() != splitCount) return null
    val prefix = first.name.removeSuffix(m.value)
    return (1..splitCount).map { File(first.parentFile, "%s-%05d-of-%05d.gguf".format(prefix, it, splitCount)) }
  }
}

/** Which file a path names: the inode, its size and its modification time. A replaced file differs in at least the inode. */
internal data class FileIdentity(val key: String?, val size: Long, val modifiedNanos: Long) {
  companion object {
    fun of(file: File): FileIdentity {
      val a = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
      return FileIdentity(a.fileKey()?.toString(), a.size(), a.lastModifiedTime().to(TimeUnit.NANOSECONDS))
    }
  }
}

/**
 * The files a load will hand to llama.cpp, opened and checked as one set: each is held open (so its
 * inode can't be recycled) while its header is checked through that same open file, and its
 * [FileIdentity] is remembered. [requireUnchanged] then tells whether the names still lead to those
 * very files: a download that moved a new file into place between the check and the native open is
 * caught, instead of llama.cpp reading something nobody checked.
 */
internal class PinnedFiles private constructor(private val pinned: List<Triple<File, FileInputStream, FileIdentity>>) : Closeable {
  val files: List<File>
    get() = pinned.map { it.first }

  /** Throws [InvalidModelFileException] ([GgufProblem.CHANGED]) if a name no longer leads to the file that was checked. */
  fun requireUnchanged() {
    for ((file, _, id) in pinned) {
      val now = try { FileIdentity.of(file) } catch (e: IOException) { throw InvalidModelFileException(GgufProblem.CHANGED) }
      if (now != id) throw InvalidModelFileException(GgufProblem.CHANGED)
    }
  }

  override fun close() {
    pinned.forEach { runCatching { it.second.close() } }
  }

  companion object {
    /**
     * Opens and checks [first] (and, if its header says the model is split, every other part, as
     * llama.cpp names them) and [projector]. Throws [InvalidModelFileException] naming the first
     * problem; nothing stays open then.
     */
    fun open(first: File, projector: File?): PinnedFiles {
      val opened = ArrayList<Triple<File, FileInputStream, FileIdentity>>()
      try {
        val head = openOne(first, opened)
        val parts = GgufSplit.parts(first, head.splitCount) ?: throw InvalidModelFileException(GgufProblem.BAD_SPLIT)
        for (part in parts.drop(1)) {
          val inspected = openOne(part, opened)
          if (inspected.problem == null && inspected.splitCount != head.splitCount) throw InvalidModelFileException(GgufProblem.BAD_SPLIT)
        }
        if (projector != null) openOne(projector, opened, isProjector = true)
        return PinnedFiles(opened)
      } catch (t: Throwable) {
        opened.forEach { runCatching { it.second.close() } }
        throw t
      }
    }

    private fun openOne(
      file: File,
      into: MutableList<Triple<File, FileInputStream, FileIdentity>>,
      isProjector: Boolean = false,
    ): GgufHeader.Inspection {
      val before =
        try {
          FileIdentity.of(file)
        } catch (e: IOException) {
          throw InvalidModelFileException(GgufProblem.UNREADABLE, isProjector)
        }
      val stream =
        try {
          FileInputStream(file)
        } catch (e: IOException) {
          throw InvalidModelFileException(GgufProblem.UNREADABLE, isProjector)
        }
      into += Triple(file, stream, before)
      // The name must still lead to what was just opened; then the check reads that open file.
      val after = try { FileIdentity.of(file) } catch (e: IOException) { throw InvalidModelFileException(GgufProblem.CHANGED, isProjector) }
      if (after != before) throw InvalidModelFileException(GgufProblem.CHANGED, isProjector)
      val inspected =
        try {
          GgufHeader.inspect(BufferedInputStream(stream, 64 * 1024), before.size, isProjector)
        } catch (e: IOException) {
          GgufHeader.Inspection(GgufProblem.UNREADABLE)
        }
      inspected.problem?.let { throw InvalidModelFileException(it, isProjector) }
      return inspected
    }
  }
}

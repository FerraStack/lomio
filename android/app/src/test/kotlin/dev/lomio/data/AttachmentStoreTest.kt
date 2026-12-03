package dev.lomio.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AttachmentStoreTest {
  @get:Rule val tmp = TemporaryFolder()

  @Test
  fun savesAScaledJpegAndAThumbnail() {
    val store = AttachmentStore(tmp.root)
    val big = Bitmap.createBitmap(3000, 1500, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
    val name = store.save(big)
    val stored = BitmapFactory.decodeFile(store.file(name).path)
    assertEquals(1024, stored.width)
    assertEquals(512, stored.height)
    val thumb = BitmapFactory.decodeFile(store.thumbnail(name).path)
    assertEquals(512, thumb.width)
    assertEquals(256, thumb.height)
  }

  private fun png(w: Int, h: Int): ByteArray =
    ByteArrayOutputStream().also { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

  /** Everything the store left in its folder (the thumbnails folder included). */
  private fun leftovers(): List<String> = tmp.root.walkTopDown().filter { it.isFile }.map { it.name }.toList()

  /** A stream with no known length that never ends, counting what was read from it. */
  private class Endless : InputStream() {
    var read = 0L

    override fun read(): Int {
      read++
      return 0x41
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
      b.fill(0x41, off, off + len)
      read += len
      return len
    }
  }

  @Test
  fun anOrdinaryImageIsImportedScaledWithAThumbnailAndNoTemporaryCopy() = runTest {
    val store = AttachmentStore(tmp.root)
    // (Robolectric has no working platform ImageDecoder: the decode step is the plain bitmap decoder here;
    // the real one runs in the emulator test.)
    val name = store.importFrom({ ByteArrayInputStream(png(3000, 1500)) }, decode = { BitmapFactory.decodeFile(it.path) })
    val stored = BitmapFactory.decodeFile(store.file(name).path)
    assertEquals(1024, stored.width)
    assertEquals(512, stored.height)
    assertTrue(store.thumbnail(name).exists())
    assertTrue("only the image and its thumbnail remain: ${leftovers()}", leftovers().all { it == name })
  }

  @Test
  fun aStreamOfUnknownLengthIsReadOnlyUpToTheByteLimit() = runTest {
    val store = AttachmentStore(tmp.root)
    val endless = Endless()
    val limit = 100_000L
    val e = assertThrows(ImageRejected.TooBig::class.java) { runBlocking { store.importFrom({ endless }, ImportLimits(maxBytes = limit)) } }
    assertEquals(limit, e.limit)
    // The read stopped right after the limit (one buffer of slack), it did not drain the stream.
    assertTrue("read ${endless.read} bytes", endless.read <= limit + 64 * 1024)
    assertEquals(emptyList<String>(), leftovers())
  }

  @Test
  fun aKnownBigImageIsRefusedByItsBytesBeforeAnythingIsDecoded() = runTest {
    val store = AttachmentStore(tmp.root)
    val data = png(600, 600)
    assertThrows(ImageRejected.TooBig::class.java) {
      runBlocking { store.importFrom({ ByteArrayInputStream(data) }, ImportLimits(maxBytes = (data.size - 1).toLong())) }
    }
    assertEquals(emptyList<String>(), leftovers())
    // Exactly at the limit is fine.
    val name = store.importFrom({ ByteArrayInputStream(data) }, ImportLimits(maxBytes = data.size.toLong()), decode = { BitmapFactory.decodeFile(it.path) })
    assertTrue(store.file(name).exists())
  }

  @Test
  fun sourceDimensionsOverTheLimitAreRefusedFromTheHeaderAlone() = runTest {
    val store = AttachmentStore(tmp.root)
    // Tiny file, huge picture: 16,385 x 1 is far below the byte limit but over the side limit.
    val wide = png(AttachmentStore.MAX_SOURCE_SIDE_PX + 1, 1)
    val e = assertThrows(ImageRejected.TooLarge::class.java) { runBlocking { store.importFrom({ ByteArrayInputStream(wide) }) } }
    assertEquals(AttachmentStore.MAX_SOURCE_SIDE_PX + 1, e.width)
    assertEquals(emptyList<String>(), leftovers())
    // The pixel budget is checked too, whatever the sides.
    val square = png(300, 300)
    assertThrows(ImageRejected.TooLarge::class.java) {
      runBlocking { store.importFrom({ ByteArrayInputStream(square) }, ImportLimits(maxPixels = 299L * 300)) }
    }
    assertEquals(emptyList<String>(), leftovers())
    assertTrue(store.file(store.importFrom({ ByteArrayInputStream(square) }, ImportLimits(maxPixels = 300L * 300), decode = { BitmapFactory.decodeFile(it.path) })).exists())
  }

  @Test
  fun unreadableInputLeavesNoAttachmentAndNoPartialCopy() = runTest {
    val store = AttachmentStore(tmp.root)
    assertThrows(IOException::class.java) { runBlocking { store.importFrom({ ByteArrayInputStream("not an image at all".toByteArray()) }) } }
    assertThrows(IOException::class.java) { runBlocking { store.importFrom({ null }) } }
    // A stream that fails half way.
    val broken =
      object : InputStream() {
        var n = 0

        override fun read(): Int = throw IOException("boom")

        override fun read(b: ByteArray, off: Int, len: Int): Int {
          if (n++ == 0) return 10.also { b.fill(1, off, off + 10) }
          throw IOException("boom")
        }
      }
    assertThrows(IOException::class.java) { runBlocking { store.importFrom({ broken }) } }
    assertEquals(emptyList<String>(), leftovers())
  }

  @Test
  fun aFailureWhileSavingLeavesNeitherTheImageNorItsThumbnail() {
    // The thumbnail folder can't be created: a file sits where it should be.
    File(tmp.root, "thumbs").writeText("in the way")
    val store = AttachmentStore(tmp.root)
    assertThrows(Exception::class.java) { store.save(Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)) }
    assertEquals(listOf("thumbs"), leftovers())
  }

  @Test
  fun fitInsideKeepsSmallImagesAndAspect() {
    assertEquals(800 to 600, AttachmentStore.fitInside(800, 600, 1024))
    assertEquals(768 to 1024, AttachmentStore.fitInside(3000, 4000, 1024))
  }

  @Test
  fun sweepRemovesOnlyOldUnreferencedFiles() = runTest {
    var now = 10_000_000L
    val store = AttachmentStore(tmp.root) { now }
    val bmp = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
    val kept = store.save(bmp)
    val orphan = store.save(bmp)
    val fresh = store.save(bmp)
    store.file(kept).setLastModified(1_000)
    store.file(orphan).setLastModified(1_000)
    store.file(fresh).setLastModified(now - 1_000)
    assertEquals(1, store.sweep(referenced = setOf(kept), graceMs = 60_000))
    assertTrue(store.file(kept).exists())
    assertFalse(store.file(orphan).exists())
    assertFalse(store.thumbnail(orphan).exists())
    assertTrue("too new to be an orphan", store.file(fresh).exists())
  }
}

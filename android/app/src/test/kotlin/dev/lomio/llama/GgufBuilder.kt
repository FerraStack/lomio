package dev.lomio.llama

import java.io.ByteArrayOutputStream

/** Builds tiny GGUF files (little endian, no tensors) for tests of what happens around the native loader. */
object GgufBuilder {
  private class Out {
    val b = ByteArrayOutputStream()

    fun u16(v: Int) = apply { b.write(v and 0xff); b.write((v shr 8) and 0xff) }

    fun u32(v: Long) = apply { for (i in 0 until 4) b.write(((v shr (8 * i)) and 0xff).toInt()) }

    fun u64(v: Long) = apply { for (i in 0 until 8) b.write(((v shr (8 * i)) and 0xff).toInt()) }

    fun str(s: String) = apply { val x = s.toByteArray(); u64(x.size.toLong()); b.write(x) }
  }

  /**
   * A sound GGUF header with no tensors. With [splitCount] > 1 it carries `split.count` and
   * `split.no` ([splitNo], 0 for the first part) like a gguf-split part.
   */
  fun file(splitCount: Int = 1, splitNo: Int = 0): ByteArray {
    val o = Out()
    o.b.write("GGUF".toByteArray())
    o.u32(3).u64(0).u64(if (splitCount > 1) 2 else 0)
    if (splitCount > 1) {
      o.str("split.no").u32(2).u16(splitNo)
      o.str("split.count").u32(2).u16(splitCount)
    }
    val header = o.b.toByteArray()
    return header + ByteArray((32 - header.size % 32) % 32 + 32)
  }

  /** A sound header with one u32 [key]: the wrong type for `split.no` and for a projector's flags. */
  fun withU32(key: String, value: Long = 1): ByteArray {
    val o = Out()
    o.b.write("GGUF".toByteArray())
    o.u32(3).u64(0).u64(1)
    o.str(key).u32(4).u32(value)
    val header = o.b.toByteArray()
    return header + ByteArray((32 - header.size % 32) % 32 + 32)
  }

  /** The name of part [n] (1-based) of [count] parts of [prefix], as llama.cpp spells it. */
  fun partName(prefix: String, n: Int, count: Int) = "%s-%05d-of-%05d.gguf".format(prefix, n, count)

  /** One F32 tensor of four elements (16 bytes) with only [dataBytes] bytes of data after the header. */
  fun withShortTensor(dataBytes: Int = 4): ByteArray {
    val o = Out()
    o.b.write("GGUF".toByteArray())
    o.u32(3).u64(1).u64(0)
    o.str("w").u32(1).u64(4).u32(0).u64(0)
    val header = o.b.toByteArray()
    return header + ByteArray((32 - header.size % 32) % 32) + ByteArray(dataBytes)
  }

  /** A header whose one array key holds [count] empty strings: 8 bytes each in the file, hundreds in native memory. */
  fun withEmptyStrings(count: Int): ByteArray {
    val o = Out()
    o.b.write("GGUF".toByteArray())
    o.u32(3).u64(0).u64(1)
    o.str("tokenizer.ggml.tokens").u32(9).u32(8).u64(count.toLong())
    val head = o.b.toByteArray()
    val body = ByteArray(count * 8)
    val all = head + body
    return all + ByteArray((32 - all.size % 32) % 32)
  }
}

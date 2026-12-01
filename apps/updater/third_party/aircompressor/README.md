# aircompressor (zstd decoder), vendored

- What: the Zstandard decoder of aircompressor, used by the update engine to unpack a whole-system payload
  (system.img.zst) as it streams it into the spare partition (docs/specs/UPDATES.md, "Whole-system payloads").
- Upstream: https://github.com/airlift/aircompressor, release 0.27, from Maven Central
  `io.airlift:aircompressor:0.27:sources` (sources jar SHA-1 ff6cc42cd53af9bd8098867a00a1f1e2f4bd0abb).
- Licence: Apache License 2.0 (LICENSE beside this file). The same text ships inside the APK as
  META-INF/LICENSE-aircompressor.txt (apps/updater/core/src/main/resources). Upstream has no NOTICE file.
- Where: apps/updater/core/src/main/java/io/airlift/compress (package names kept).
- Files taken: MalformedInputException and, from zstd/, BitInputStream, Constants, FiniteStateEntropy, FrameHeader,
  FseTableReader, Huffman, Util, XxHash64, ZstdFrameDecompressor, ZstdIncrementalFrameDecompressor, ZstdInputStream.
- Changes (each changed file says so under its licence header):
  - Decoder only: the compressor half of FiniteStateEntropy and Util.cycleLog removed; FseTableReader carries its own
    copy of spreadSymbols (from FseCompressionTable, not taken).
  - UnsafeUtil rewritten: sun.misc.Unsafe replaced by bounds-checked byte[] access through VarHandle views, so the
    same code runs on the desktop JVM (tests) and on Android's runtime (the engine), and a malformed frame can only
    end in an exception. ARRAY_BYTE_BASE_OFFSET is a constant of this class instead of Unsafe's.
- Limits kept from upstream: a frame's window is at most 8 MiB (ZstdFrameDecompressor.MAX_WINDOW_SIZE), so the
  decoder's memory is bounded; the release tool compresses with a window of at most 8 MiB and checks it.

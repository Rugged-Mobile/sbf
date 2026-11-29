package za.co.ruggedmobile.sbf

import za.co.ruggedmobile.sbf.testkit.ChunkedBytes
import za.co.ruggedmobile.sbf.testkit.SbfEncoder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class SbfBlockReaderTest {
    private fun block(tow: Long, number: Int = BlockNumber.RECEIVER_STATUS_2) =
        SbfEncoder.block(number, tow = tow, wnc = 2300) { u8(1); u8(0); u32(100) }

    /** Source delivering the stream in 7-byte pieces to exercise refills. */
    private fun source(vararg chunks: ByteArray): ByteSource {
        val c = ChunkedBytes(SbfEncoder.concat(*chunks))
        return ByteSource(c::read)
    }

    @Test
    fun findsBlocksBetweenGarbage() {
        val garbage = "junk$$@@x".encodeToByteArray()
        val reader = SbfBlockReader(source(garbage, block(1000), garbage, block(2000), garbage))
        assertEquals(1000L, reader.next()!!.tow)
        assertEquals(2000L, reader.next()!!.tow)
        assertNull(reader.next())
        assertEquals(0, reader.crcErrors)
    }

    @Test
    fun resyncsInsideACorruptedBlock() {
        // A block with a bad CRC whose payload hides a complete valid block: scanning resumes
        // at the byte after the rejected '$' and finds the inner block.
        val inner = block(1234)
        val outer = SbfEncoder.block(BlockNumber.RECEIVER_STATUS_2, tow = 999, wnc = 1) { bytes(inner) }
        outer[outer.size - 1] = (outer[outer.size - 1] + 1).toByte()
        val reader = SbfBlockReader(source(outer))
        assertEquals(1234L, reader.next()!!.tow)
        assertNull(reader.next())
        assertEquals(1, reader.crcErrors)
    }

    @Test
    fun rejectsTooShortAndTruncatedBlocks() {
        val tooShort = byteArrayOf('$'.code.toByte(), '@'.code.toByte(), 0, 0, 0, 0, 12, 0, 0, 0, 0, 0)
        val truncated = block(5).copyOf(15)
        val reader = SbfBlockReader(source(tooShort, block(7), truncated))
        assertEquals(7L, reader.next()!!.tow)
        assertNull(reader.next())
    }

    @Test
    fun peekDoesNotConsume() {
        val a = block(1)
        val b = block(2)
        val reader = SbfBlockReader(source(a, b))
        val peeked = reader.peek()
        assertEquals(1L, peeked!!.tow)
        assertEquals(1L, reader.next()!!.tow)
        assertEquals(a.size.toLong(), reader.position)
        assertEquals(2L, reader.peek()!!.tow)
        assertEquals(2L, reader.next()!!.tow)
        assertEquals((a.size + b.size).toLong(), reader.position)
        assertNull(reader.peek())
        assertNull(reader.next())
    }

    @Test
    fun nextReturnsTheSameViewObject() {
        val reader = SbfBlockReader(source(block(1), block(2)))
        val first = reader.next()
        val second = reader.next()
        assertSame(first, second)
        assertEquals(2L, second!!.tow)
    }

    @Test
    fun decodesIdFields() {
        val raw = SbfEncoder.block(BlockNumber.MEAS_EPOCH_2, revision = 1, tow = 0xFFFFFFFFL, wnc = 65535) { u8(0) }
        val b = SbfBlockReader(source(raw)).next()!!
        assertEquals(BlockNumber.MEAS_EPOCH_2, b.number)
        assertEquals(1, b.revision)
        assertEquals(false, b.isTimeValid)
    }

    /**
     * The block returned by next() must stay intact while peek() reads far ahead, even when
     * that forces the buffer to be compacted (minimum-size buffer, big blocks, garbage between).
     */
    @Test
    fun currentBlockSurvivesPeekWithCompaction() {
        val big = { tow: Long, fill: Int ->
            SbfEncoder.block(BlockNumber.RECEIVER_STATUS_2, tow = tow, wnc = 2300) {
                repeat(60_000) { u8((it * fill) and 0x7F) }
            }
        }
        val blocks = (1..6).map { big(it * 1000L, it) }
        val garbage = ByteArray(5000) { 0x11 }
        val stream = mutableListOf<ByteArray>()
        for (b in blocks) { stream += b; stream += garbage }
        val reader = SbfBlockReader(ByteArraySource(SbfEncoder.concat(*stream.toTypedArray())), bufferSize = 0)

        for (expected in blocks) {
            val cur = reader.next()!!
            val peeked = reader.peek()
            // Compare after the peek: compaction may have moved the current block.
            assertContentEquals(expected, cur.toByteArray())
            if (peeked != null) assertEquals(cur.tow + 1000, peeked.tow)
        }
        assertNull(reader.next())
    }

    // --- Live streams (liveResync) ----------------------------------------------------------

    /**
     * A live link: hands out [chunks] one per read, then has nothing more for now. A real
     * link would block there; this throws, so a reader that waits fails instead of hanging.
     */
    private class LiveSource(vararg chunks: ByteArray) : ByteSource {
        private val pending = ArrayDeque(chunks.toList())
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val chunk = pending.removeFirstOrNull() ?: throw WouldBlock()
            require(chunk.size <= length)
            chunk.copyInto(buffer, offset)
            return chunk.size
        }
    }

    private class WouldBlock : RuntimeException("the reader waits for more data")

    /** The header of a false block start: `$@`, any CRC and ID, and a 60000-byte Length (a multiple of 4). */
    private val falseStart = byteArrayOf('$'.code.toByte(), '@'.code.toByte(), 1, 2, 3, 4, 0x60, 0xEA.toByte())

    /** Issue 7: without liveResync, a false start holds back the blocks behind it (the C behaviour). */
    @Test
    fun falseStartHoldsBackLaterBlocksByDefault() {
        val reader = SbfBlockReader(LiveSource(falseStart, block(1000), block(2000)), requireLengthMultipleOf4 = true)
        assertFailsWith<WouldBlock> { reader.next() }
    }

    /** Issue 7: with liveResync, the first complete block inside the false start's span rejects it. */
    @Test
    fun liveResyncRejectsAFalseStartOnceARealBlockArrives() {
        val reader = SbfBlockReader(
            LiveSource(falseStart, "junk".encodeToByteArray(), block(1000), block(2000)),
            requireLengthMultipleOf4 = true,
            liveResync = true,
        )
        assertEquals(1000L, reader.next()!!.tow)
        assertEquals(2000L, reader.next()!!.tow)
        assertFailsWith<WouldBlock> { reader.next() } // nothing more yet: a real link waits here
    }

    /** A large real block arriving in small pieces is not taken for a false start. */
    @Test
    fun liveResyncKeepsALargeBlockArrivingSlowly() {
        // Noise in the payload, including "$@" sequences that start no valid block.
        val noise = kotlin.random.Random(7).nextBytes(6000)
        for (i in 0 until noise.size - 1 step 97) { noise[i] = '$'.code.toByte(); noise[i + 1] = '@'.code.toByte() }
        val big = SbfEncoder.block(BlockNumber.RECEIVER_STATUS_2, tow = 5000, wnc = 2300) { bytes(noise) }
        val pieces = (big.indices step 64).map { big.copyOfRange(it, minOf(it + 64, big.size)) }
        val reader = SbfBlockReader(LiveSource(*pieces.toTypedArray(), block(6000)), requireLengthMultipleOf4 = true, liveResync = true)
        val first = reader.next()!!
        assertEquals(5000L, first.tow)
        assertEquals(big.size, first.length)
        assertEquals(6000L, reader.next()!!.tow)
    }

    @Test
    fun liveResyncReadsAFileLikeTheDefault() {
        val garbage = "junk$$@@x".encodeToByteArray()
        val data = SbfEncoder.concat(garbage, block(1000), garbage, block(2000), falseStart, block(3000), block(4000))
        fun tows(live: Boolean): List<Long> {
            val reader = SbfBlockReader(source(data), liveResync = live)
            return generateSequence { reader.next()?.tow }.toList()
        }
        // At the end of a file the false start runs out of input, as without liveResync.
        assertEquals(tows(live = false), tows(live = true))
        assertEquals(listOf(1000L, 2000L, 3000L, 4000L), tows(live = true))
    }

    @Test
    fun byteArraySourceRewinds() {
        val data = SbfEncoder.concat(block(1), block(2))
        val src = ByteArraySource(data)
        repeat(2) {
            val reader = SbfBlockReader(src)
            assertEquals(1L, reader.next()!!.tow)
            assertEquals(2L, reader.next()!!.tow)
            assertNull(reader.next())
            src.rewind()
        }
    }

    @Test
    fun wrapViewsCallerBytes() {
        val raw = SbfEncoder.concat(byteArrayOf(9, 9, 9), block(42))
        val view = SbfBlock().wrap(raw, 3)
        assertEquals(42L, view.tow)
        assertEquals(0, view.u8(view.length)) // past the end reads 0
        assertEquals(0, view.u8(-1))
        assertFailsWith<IllegalArgumentException> { SbfBlock().wrap(raw, 3, raw.size) }
    }
}

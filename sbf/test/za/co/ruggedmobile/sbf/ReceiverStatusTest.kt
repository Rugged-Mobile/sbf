package za.co.ruggedmobile.sbf

import za.co.ruggedmobile.sbf.testkit.SbfEncoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReceiverStatusTest {
    /** ReceiverStatus rev 1 (block 4014) with no AGC sub-blocks. */
    private fun status(cpu: Int, rxError: Long) = SbfBlock().wrap(
        SbfEncoder.block(BlockNumber.RECEIVER_STATUS_2, revision = 1, tow = 345_600_000, wnc = 2390) {
            u8(cpu); u8(0) // CPULoad, ExtError
            u32(3_600); u32(0x0102); u32(rxError) // UpTime, RxState, RxError
            u8(0); u8(4); u8(7); u8(140) // N, SBLength, CmdCount, Temperature
        },
    )

    @Test
    fun congestionFlagAndFields() {
        // As a mosaic-G5 reported it while the host left its USB port unread (gnss-demo issue 24).
        val b = status(cpu = 24, rxError = 0x40)
        assertEquals(BlockNumber.RECEIVER_STATUS_2, b.number)
        assertEquals(24, ReceiverStatus.cpuLoadPercent(b))
        assertEquals(3_600, ReceiverStatus.upTimeS(b))
        assertEquals(0x0102, ReceiverStatus.rxState(b))
        assertEquals(ReceiverStatus.RxError.CONGESTION, ReceiverStatus.rxError(b))
        assertTrue(ReceiverStatus.isCongested(b))
    }

    @Test
    fun otherErrorsAreNotCongestion() {
        val b = status(cpu = 255, rxError = ReceiverStatus.RxError.ANTENNA or ReceiverStatus.RxError.CPU_OVERLOAD)
        assertFalse(ReceiverStatus.isCongested(b))
        assertEquals(-1, ReceiverStatus.cpuLoadPercent(b))
        assertFalse(ReceiverStatus.isCongested(status(cpu = 20, rxError = 0)))
    }
}

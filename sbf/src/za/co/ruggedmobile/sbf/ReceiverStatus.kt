package za.co.ruggedmobile.sbf

/**
 * Field accessors for ReceiverStatus (block 4014, [BlockNumber.RECEIVER_STATUS_2]): CPU load,
 * uptime, receiver state and the error flags, e.g. output congestion. Like the PVT accessors,
 * they read straight from the block and do not check [SbfBlock.number].
 */
object ReceiverStatus {
    /** Bits of the `RxError` field (SBF Reference Guide). */
    object RxError {
        const val SOFTWARE = 1L shl 3
        const val WATCHDOG = 1L shl 4
        const val ANTENNA = 1L shl 5

        /** Output data congestion on one or more of the receiver's ports: output is being dropped. */
        const val CONGESTION = 1L shl 6
        const val MISSED_EVENT = 1L shl 8
        const val CPU_OVERLOAD = 1L shl 9
        const val INVALID_CONFIG = 1L shl 10
        const val OUT_OF_GEOFENCE = 1L shl 11
    }

    /** CPU load in percent, or -1 if not available. */
    fun cpuLoadPercent(b: SbfBlock): Int = b.u8(14).let { if (it == Dnu.U8) -1 else it }

    /** Seconds since the receiver started. */
    fun upTimeS(b: SbfBlock): Long = b.u32(16)

    /** The `RxState` bit field. */
    fun rxState(b: SbfBlock): Long = b.u32(20)

    /** The `RxError` bit field, see [RxError]. */
    fun rxError(b: SbfBlock): Long = b.u32(24)

    /** True when the receiver reports output congestion ([RxError.CONGESTION]). */
    fun isCongested(b: SbfBlock): Boolean = rxError(b) and RxError.CONGESTION != 0L
}

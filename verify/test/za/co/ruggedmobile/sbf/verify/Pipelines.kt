package za.co.ruggedmobile.sbf.verify

import za.co.ruggedmobile.sbf.MeasEpoch
import za.co.ruggedmobile.sbf.MeasEpochCollector
import za.co.ruggedmobile.sbf.MeasEpochSink
import za.co.ruggedmobile.sbf.SbfBlockReader

/**
 * The workloads of the allocation and memory tests. Each one reads every byte,
 * decodes every measurement epoch, and folds a few values into a checksum so the JIT cannot
 * drop any of the work.
 */
object Pipelines {
    enum class Stage { FRAMING, MEASUREMENTS }

    /** Consumer for the new library: reads every channel and every valid set, allocation-free. */
    class NewSink : MeasEpochSink {
        var epochs = 0L
        var checksum = 0.0

        override fun onEpoch(epoch: MeasEpoch) {
            epochs++
            var acc = epoch.towMs.toDouble()
            for (ch in 0 until epoch.channelCount) {
                val first = ch * MeasEpoch.SETS_PER_CHANNEL
                for (s in first until first + MeasEpoch.SETS_PER_CHANNEL) {
                    if (epoch.isValid(s)) acc += epoch.prM(s) + epoch.cn0DbHz(s) + epoch.lockTimeMs(s)
                }
            }
            checksum += acc
        }
    }

    /** New library over [source]; returns a checksum. */
    fun runNew(source: za.co.ruggedmobile.sbf.ByteSource, stage: Stage, sink: NewSink = NewSink()): Double {
        val reader = SbfBlockReader(source)
        if (stage == Stage.FRAMING) {
            var acc = 0L
            while (true) {
                val b = reader.next() ?: break
                acc += b.length + b.number
            }
            return acc.toDouble()
        }
        val collector = MeasEpochCollector(reader, MeasEpochCollector.ALL, sink)
        while (true) {
            val b = reader.next() ?: break
            collector.add(b)
        }
        collector.flush()
        return sink.checksum + sink.epochs
    }

}

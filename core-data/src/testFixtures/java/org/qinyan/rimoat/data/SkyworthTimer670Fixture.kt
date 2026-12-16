package org.qinyan.rimoat.data

/** Synthetic timer payloads at the hour-restoration boundary. */
object SkyworthTimer670Fixture {
    fun frame(minutes: Int, timerFlag: Int = 0x20, mode: Int = 0x65): IntArray {
        val bytes = intArrayOf(0xb9, 0, 0, timerFlag, 0, 0, 0, mode, 0x80 or (minutes % 60), 0, 0, 0, 0x0d, 0)
        bytes[13] = bytes.take(13).sum() and 0xff
        return (listOf(38000, 3047, 3047, 3047, 4432) + bytes.flatMap { byte ->
            (7 downTo 0).flatMap { bit -> listOf(554, if (byte and (1 shl bit) == 0) 554 else 1662) }
        } + 554).toIntArray()
    }

    fun decode(frame: IntArray): List<Int> = frame.drop(5).dropLast(1).toList().chunked(16).map { pulses ->
        pulses.chunked(2).fold(0) { byte, pulse ->
            require(pulse[0] == 554 && pulse[1] in listOf(554, 1662))
            (byte shl 1) or if (pulse[1] == 1662) 1 else 0
        }
    }
}

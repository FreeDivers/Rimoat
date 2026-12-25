package org.qinyan.rimoat.hardware

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable
enum class CaptureSource { HARDWARE, DEMO }

sealed interface IrSignal {
    /** Raw alternating on/off pulse durations in microseconds */
    @Serializable(with = IrSignalRawSerializer::class)
    class Raw(
        val frequencyHz: Int = 38000,
        patternMicros: IntArray,
        /** Absent on ordinary transmit signals and data created before capture tracking. */
        val captureSource: CaptureSource? = null
    ) : IrSignal {
        private val _patternMicros: IntArray = patternMicros.copyOf()

        val patternMicros: IntArray
            get() = _patternMicros.copyOf()

        val isDemo: Boolean get() = captureSource == CaptureSource.DEMO

        fun copy(
            frequencyHz: Int = this.frequencyHz,
            patternMicros: IntArray = this._patternMicros,
            captureSource: CaptureSource? = this.captureSource
        ): Raw = Raw(frequencyHz, patternMicros, captureSource)

        operator fun component1(): Int = frequencyHz
        operator fun component2(): IntArray = patternMicros
        operator fun component3(): CaptureSource? = captureSource

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false
            other as Raw
            if (frequencyHz != other.frequencyHz || captureSource != other.captureSource) return false
            if (!_patternMicros.contentEquals(other._patternMicros)) return false
            return true
        }

        override fun hashCode(): Int {
            var result = frequencyHz
            result = 31 * result + _patternMicros.contentHashCode()
            result = 31 * result + captureSource.hashCode()
            return result
        }

        override fun toString(): String {
            return "IrSignal.Raw(frequency=${frequencyHz}Hz, pulses=${_patternMicros.size})"
        }
    }

    /** NEC with an 8-bit command and either an 8-bit or extended 16-bit address. */
    data class Nec(
        val address: Int,
        val command: Int,
        /** Defaults to the legacy address convention. Set true for extended addresses below 0x0100. */
        val extended: Boolean = (address and 0xFF00) != 0
    ) : IrSignal {
        override fun toString(): String {
            val addrHex = "0x" + address.toString(16).padStart(4, '0').uppercase()
            val cmdHex = "0x" + command.toString(16).padStart(2, '0').uppercase()
            return "IrSignal.Nec(addr=$addrHex, cmd=$cmdHex)"
        }
    }
}

@Serializable
private class IrSignalRawSurrogate(
    val frequencyHz: Int = 38000,
    val patternMicros: IntArray,
    val captureSource: CaptureSource? = null
)

object IrSignalRawSerializer : KSerializer<IrSignal.Raw> {
    override val descriptor: SerialDescriptor = SerialDescriptor(
        "org.qinyan.rimoat.hardware.IrSignal.Raw",
        IrSignalRawSurrogate.serializer().descriptor
    )

    override fun serialize(encoder: Encoder, value: IrSignal.Raw) {
        encoder.encodeSerializableValue(
            IrSignalRawSurrogate.serializer(),
            IrSignalRawSurrogate(value.frequencyHz, value.patternMicros, value.captureSource)
        )
    }

    override fun deserialize(decoder: Decoder): IrSignal.Raw {
        val surrogate = decoder.decodeSerializableValue(IrSignalRawSurrogate.serializer())
        return IrSignal.Raw(surrogate.frequencyHz, surrogate.patternMicros, surrogate.captureSource)
    }
}


package com.androidremote.domain.hid

import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import kotlin.math.abs

data class HidReportPacket(
    val generation: Long,
    val reportId: Int,
    val payload: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HidReportPacket) return false
        return generation == other.generation &&
            reportId == other.reportId &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = generation.hashCode()
        result = 31 * result + reportId
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

data class HidInputSnapshot(
    val connectionGeneration: Long = 0L,
    val authorizedHostAddress: String? = null,
    val mouseButtonMask: Int = 0,
    val pendingMoveX: Int = 0,
    val pendingMoveY: Int = 0,
    val pendingScrollUnits: Int = 0,
    val droppedPacketCount: Long = 0L
)

/**
 * Deterministic, thread-safe input state manager for production BluetoothHidTransport.
 * Preserves mouse button state across every movement/scroll report, splits signed 8-bit overflow,
 * maintains a bounded FIFO queue, invalidates stale generations on disconnect/transport switch,
 * and produces safe neutral release reports before controlled disconnect.
 */
class HidInputStateManager(
    val maxQueueSize: Int = DEFAULT_MAX_QUEUE_SIZE
) {
    private val lock = Any()

    private var connectionGeneration: Long = 0L
    private var isConnected: Boolean = false
    private var authorizedHostAddress: String? = null

    private var mouseButtonMask: Int = 0
    private var pendingMoveX: Int = 0
    private var pendingMoveY: Int = 0
    private var scrollWheelAccumulator: Int = 0

    private val outboundQueue: ArrayDeque<HidReportPacket> = ArrayDeque()
    private var droppedPacketCount: Long = 0L

    fun onAuthorizedHostConnected(hostAddress: String): Long = synchronized(lock) {
        connectionGeneration++
        isConnected = true
        authorizedHostAddress = hostAddress.uppercase()
        clearInputStateLocked()
        connectionGeneration
    }

    fun isAuthorizedActiveHost(hostAddress: String?): Boolean = synchronized(lock) {
        isConnected && hostAddress != null &&
            authorizedHostAddress != null &&
            authorizedHostAddress.equals(hostAddress, ignoreCase = true)
    }

    fun currentGeneration(): Long = synchronized(lock) { connectionGeneration }

    fun snapshot(): HidInputSnapshot = synchronized(lock) {
        HidInputSnapshot(
            connectionGeneration = connectionGeneration,
            authorizedHostAddress = authorizedHostAddress,
            mouseButtonMask = mouseButtonMask,
            pendingMoveX = pendingMoveX,
            pendingMoveY = pendingMoveY,
            pendingScrollUnits = scrollWheelAccumulator,
            droppedPacketCount = droppedPacketCount
        )
    }

    fun accumulatePointerDelta(dx: Int, dy: Int) = synchronized(lock) {
        if (!isConnected || (dx == 0 && dy == 0)) return
        pendingMoveX += dx
        pendingMoveY += dy
    }

    /**
     * Converts Windows WHEEL_DELTA units (120 = 1 notch) into integer HID wheel steps
     * while preserving sub-notch residual.
     */
    fun accumulateWheelDelta(wheelDelta: Int) = synchronized(lock) {
        if (!isConnected || wheelDelta == 0) return
        scrollWheelAccumulator += wheelDelta
    }

    fun discardPendingScrollBatch() = synchronized(lock) {
        scrollWheelAccumulator = 0
    }

    fun flushPendingMovementAndScroll(): List<HidReportPacket> = synchronized(lock) {
        if (!isConnected) return emptyList()
        sealPendingMovementAndScrollLocked()
        drainQueueLocked()
    }

    fun enqueueMouseButtonAction(button: MouseButton, action: MouseButtonAction): List<HidReportPacket> = synchronized(lock) {
        if (!isConnected) return emptyList()
        sealPendingMovementAndScrollLocked()

        val bit = HidDescriptor.buttonBitFor(button)
        when (action) {
            MouseButtonAction.DOWN -> {
                mouseButtonMask = mouseButtonMask or bit
                enqueueLocked(
                    HidReportPacket(
                        connectionGeneration,
                        HidDescriptor.REPORT_ID_MOUSE,
                        HidDescriptor.encodeMouseReport(mouseButtonMask, 0, 0, 0)
                    )
                )
            }
            MouseButtonAction.UP -> {
                mouseButtonMask = mouseButtonMask and bit.inv()
                enqueueLocked(
                    HidReportPacket(
                        connectionGeneration,
                        HidDescriptor.REPORT_ID_MOUSE,
                        HidDescriptor.encodeMouseReport(mouseButtonMask, 0, 0, 0)
                    )
                )
            }
            MouseButtonAction.CLICK -> {
                val downMask = mouseButtonMask or bit
                val upMask = mouseButtonMask and bit.inv()
                mouseButtonMask = upMask
                enqueueLocked(
                    HidReportPacket(
                        connectionGeneration,
                        HidDescriptor.REPORT_ID_MOUSE,
                        HidDescriptor.encodeMouseReport(downMask, 0, 0, 0)
                    )
                )
                enqueueLocked(
                    HidReportPacket(
                        connectionGeneration,
                        HidDescriptor.REPORT_ID_MOUSE,
                        HidDescriptor.encodeMouseReport(upMask, 0, 0, 0)
                    )
                )
            }
        }
        drainQueueLocked()
    }

    fun enqueueKeyStrokes(strokes: List<HidKeyStroke>): List<HidReportPacket> = synchronized(lock) {
        if (!isConnected || strokes.isEmpty()) return emptyList()
        sealPendingMovementAndScrollLocked()

        for (stroke in strokes) {
            enqueueLocked(
                HidReportPacket(
                    connectionGeneration,
                    HidDescriptor.REPORT_ID_KEYBOARD,
                    HidDescriptor.encodeKeyboardReport(stroke.modifierMask, listOf(stroke.usageId))
                )
            )
            enqueueLocked(
                HidReportPacket(
                    connectionGeneration,
                    HidDescriptor.REPORT_ID_KEYBOARD,
                    HidDescriptor.NEUTRAL_KEYBOARD_REPORT.copyOf()
                )
            )
        }
        drainQueueLocked()
    }

    fun prepareControlledCleanupAndInvalidate(): Pair<Long, List<HidReportPacket>> = synchronized(lock) {
        val cleanupGen = connectionGeneration
        val shouldEmit = isConnected || mouseButtonMask != 0
        val neutralReports = if (shouldEmit) {
            listOf(
                HidReportPacket(cleanupGen, HidDescriptor.REPORT_ID_MOUSE, HidDescriptor.NEUTRAL_MOUSE_REPORT.copyOf()),
                HidReportPacket(cleanupGen, HidDescriptor.REPORT_ID_KEYBOARD, HidDescriptor.NEUTRAL_KEYBOARD_REPORT.copyOf())
            )
        } else {
            emptyList()
        }

        connectionGeneration++
        isConnected = false
        authorizedHostAddress = null
        clearInputStateLocked()
        cleanupGen to neutralReports
    }

    fun invalidateSessionImmediately(): Long = synchronized(lock) {
        connectionGeneration++
        isConnected = false
        authorizedHostAddress = null
        clearInputStateLocked()
        connectionGeneration
    }

    fun isPacketValidForCurrentSession(packet: HidReportPacket): Boolean = synchronized(lock) {
        isConnected && packet.generation == connectionGeneration
    }

    private fun sealPendingMovementAndScrollLocked() {
        var remX = pendingMoveX
        var remY = pendingMoveY
        pendingMoveX = 0
        pendingMoveY = 0

        var remWheelSteps = scrollWheelAccumulator / WHEEL_DELTA_PER_NOTCH
        scrollWheelAccumulator %= WHEEL_DELTA_PER_NOTCH

        while (remX != 0 || remY != 0 || remWheelSteps != 0) {
            val stepX = remX.coerceIn(HidDescriptor.MIN_SIGNED_AXIS, HidDescriptor.MAX_SIGNED_AXIS)
            val stepY = remY.coerceIn(HidDescriptor.MIN_SIGNED_AXIS, HidDescriptor.MAX_SIGNED_AXIS)
            val stepW = remWheelSteps.coerceIn(HidDescriptor.MIN_SIGNED_AXIS, HidDescriptor.MAX_SIGNED_AXIS)

            enqueueLocked(
                HidReportPacket(
                    generation = connectionGeneration,
                    reportId = HidDescriptor.REPORT_ID_MOUSE,
                    payload = HidDescriptor.encodeMouseReport(mouseButtonMask, stepX, stepY, stepW)
                )
            )

            remX -= stepX
            remY -= stepY
            remWheelSteps -= stepW
        }
    }

    private fun enqueueLocked(packet: HidReportPacket) {
        if (outboundQueue.size >= maxQueueSize) {
            val dropIdx = outboundQueue.indexOfFirst {
                it.reportId == HidDescriptor.REPORT_ID_MOUSE &&
                    (it.payload[0].toInt() and 0xFF) == mouseButtonMask &&
                    (abs(it.payload[1].toInt()) > 0 || abs(it.payload[2].toInt()) > 0) &&
                    it.payload[3].toInt() == 0
            }
            if (dropIdx >= 0) outboundQueue.removeAt(dropIdx) else outboundQueue.removeFirst()
            droppedPacketCount++
        }
        outboundQueue.addLast(packet)
    }

    private fun drainQueueLocked(): List<HidReportPacket> {
        if (outboundQueue.isEmpty()) return emptyList()
        val drained = ArrayList<HidReportPacket>(outboundQueue.size)
        while (outboundQueue.isNotEmpty()) {
            drained.add(outboundQueue.removeFirst())
        }
        return drained
    }

    private fun clearInputStateLocked() {
        mouseButtonMask = 0
        pendingMoveX = 0
        pendingMoveY = 0
        scrollWheelAccumulator = 0
        outboundQueue.clear()
    }

    companion object {
        const val DEFAULT_MAX_QUEUE_SIZE = 64
        const val WHEEL_DELTA_PER_NOTCH = 120
    }
}

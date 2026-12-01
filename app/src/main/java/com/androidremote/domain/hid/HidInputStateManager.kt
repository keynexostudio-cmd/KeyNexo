package com.androidremote.domain.hid

import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import kotlin.math.abs
import kotlin.math.roundToInt

data class HidReportPacket(
    val generation: Long,
    val reportId: Int,
    val payload: ByteArray,
    val isCriticalTransition: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HidReportPacket) return false
        return generation == other.generation &&
            reportId == other.reportId &&
            isCriticalTransition == other.isCriticalTransition &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = generation.hashCode()
        result = 31 * result + reportId
        result = 31 * result + isCriticalTransition.hashCode()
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
    val pendingTouchScrollUnits: Int = 0,
    val coalescedMoveEvents: Long = 0L,
    val movementSplitCount: Long = 0L,
    val droppedPacketCount: Long = 0L
)

/**
 * Deterministic, thread-safe input state manager for production BluetoothHidTransport (Phase D.3.4.2).
 *
 * Guarantees:
 * - Preserves exact active mouseButtonMask across every movement and scroll report.
 * - Splits signed 8-bit movement/wheel overflow (>127 or <-127) without losing displacement.
 * - Intentional short-tap scroll ALWAYS produces at least ±1 discrete HID wheel notch and is
 *   never truncated to zero or discarded by arrow-release batch cleanup.
 * - Direction changes clear opposite-sign scroll residuals immediately.
 * - Queue saturation NEVER evicts mouse button DOWN/UP or keyboard transitions.
 * - Connection generation invalidates stale packets upon disconnect or transport switch.
 */
class HidInputStateManager(
    val maxQueueSize: Int = DEFAULT_MAX_QUEUE_SIZE
) {
    private val lock = Any()

    private var connectionGeneration: Long = 0L
    private var isConnected: Boolean = false
    private var authorizedHostAddress: String? = null

    private var mouseButtonMask: Int = 0
    private var heldKeyboardModifierMask: Int = 0
    private var pendingMoveX: Int = 0
    private var pendingMoveY: Int = 0
    private var scrollWheelAccumulator: Int = 0
    private var touchScrollAccumulator: Int = 0

    private val outboundQueue: ArrayDeque<HidReportPacket> = ArrayDeque()
    private var coalescedMoveEvents: Long = 0L
    private var movementSplitCount: Long = 0L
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

    fun hasPendingMovementOrScroll(): Boolean = synchronized(lock) {
        isConnected && (
            pendingMoveX != 0 ||
                pendingMoveY != 0 ||
                abs(scrollWheelAccumulator) >= WHEEL_DELTA_PER_NOTCH ||
                abs(touchScrollAccumulator) >= TOUCH_SCROLL_DELTA_PER_NOTCH
            )
    }

    fun snapshot(): HidInputSnapshot = synchronized(lock) {
        HidInputSnapshot(
            connectionGeneration = connectionGeneration,
            authorizedHostAddress = authorizedHostAddress,
            mouseButtonMask = mouseButtonMask,
            pendingMoveX = pendingMoveX,
            pendingMoveY = pendingMoveY,
            pendingScrollUnits = scrollWheelAccumulator,
            pendingTouchScrollUnits = touchScrollAccumulator,
            coalescedMoveEvents = coalescedMoveEvents,
            movementSplitCount = movementSplitCount,
            droppedPacketCount = droppedPacketCount
        )
    }

    fun accumulatePointerDelta(dx: Int, dy: Int) = synchronized(lock) {
        if (!isConnected || (dx == 0 && dy == 0)) return
        if (pendingMoveX != 0 || pendingMoveY != 0) {
            coalescedMoveEvents++
        }
        pendingMoveX += dx
        pendingMoveY += dy
    }

    /**
     * Converts continuous Windows WHEEL_DELTA units (120 = 1 standard notch) into discrete HID
     * wheel steps while preserving fractional remainder and clearing opposite-sign residual
     * immediately on direction change.
     */
    fun accumulateWheelDelta(wheelDelta: Int) = synchronized(lock) {
        if (!isConnected || wheelDelta == 0) return
        if ((wheelDelta > 0 && scrollWheelAccumulator < 0) ||
            (wheelDelta < 0 && scrollWheelAccumulator > 0)
        ) {
            scrollWheelAccumulator = 0
        }
        scrollWheelAccumulator += wheelDelta
    }

    /**
     * Accumulates continuous touch-scroll WHEEL_DELTA units from the trackpad scroll strip
     * using a dedicated discrete HID threshold (TOUCH_SCROLL_DELTA_PER_NOTCH = 40) so short and
     * slow gestures produce responsive discrete HID wheel notches while preserving remainder across
     * same-direction samples and clearing opposite-sign residual immediately on direction reversal.
     */
    fun accumulateTouchScrollDelta(wheelDelta: Int) = synchronized(lock) {
        if (!isConnected || wheelDelta == 0) return
        if ((wheelDelta > 0 && touchScrollAccumulator < 0) ||
            (wheelDelta < 0 && touchScrollAccumulator > 0)
        ) {
            touchScrollAccumulator = 0
        }
        touchScrollAccumulator += wheelDelta
    }

    /**
     * Intentional short tap on Up/Down scroll arrow: guarantees at least ±1 discrete HID wheel
     * notch immediately, regardless of sub-detent WHEEL_DELTA magnitudes (e.g. 60..100 units),
     * preserving active mouseButtonMask and never truncated to zero.
     */
    fun enqueueIntentionalScrollTap(wheelDelta: Int): List<HidReportPacket> = synchronized(lock) {
        if (!isConnected || wheelDelta == 0) return emptyList()
        sealPendingMovementOnlyLocked()
        scrollWheelAccumulator = 0
        touchScrollAccumulator = 0

        val sign = if (wheelDelta > 0) 1 else -1
        val notches = (abs(wheelDelta).toDouble() / WHEEL_DELTA_PER_NOTCH.toDouble())
            .roundToInt()
            .coerceAtLeast(1)
            .coerceAtMost(HidDescriptor.MAX_SIGNED_AXIS)

        enqueueLocked(
            HidReportPacket(
                generation = connectionGeneration,
                reportId = HidDescriptor.REPORT_ID_MOUSE,
                payload = HidDescriptor.encodeMouseReport(mouseButtonMask, 0, 0, sign * notches),
                isCriticalTransition = true
            )
        )
        drainQueueLocked()
    }

    /**
     * Discards ONLY un-emitted fractional scroll residual when a sustained arrow or scroll strip
     * gesture ends; never cancels already-emitted intentional taps, mouse buttons or movement.
     */
    fun discardPendingScrollBatch() = synchronized(lock) {
        scrollWheelAccumulator = 0
        touchScrollAccumulator = 0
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
                        HidDescriptor.encodeMouseReport(mouseButtonMask, 0, 0, 0),
                        isCriticalTransition = true
                    )
                )
            }
            MouseButtonAction.UP -> {
                mouseButtonMask = mouseButtonMask and bit.inv()
                enqueueLocked(
                    HidReportPacket(
                        connectionGeneration,
                        HidDescriptor.REPORT_ID_MOUSE,
                        HidDescriptor.encodeMouseReport(mouseButtonMask, 0, 0, 0),
                        isCriticalTransition = true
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
                        HidDescriptor.encodeMouseReport(downMask, 0, 0, 0),
                        isCriticalTransition = true
                    )
                )
                enqueueLocked(
                    HidReportPacket(
                        connectionGeneration,
                        HidDescriptor.REPORT_ID_MOUSE,
                        HidDescriptor.encodeMouseReport(upMask, 0, 0, 0),
                        isCriticalTransition = true
                    )
                )
            }
        }
        drainQueueLocked()
    }

    /**
     * Updates the persistent USB HID keyboard modifier byte (Report ID 2) so held modifiers
     * (Ctrl, Shift, Alt, GUI) remain active across mouse clicks and trackpad taps (Phase D.5.1.2).
     */
    fun setHeldKeyboardModifiers(hidModifierMask: Int): List<HidReportPacket> = synchronized(lock) {
        if (!isConnected) return emptyList()
        val sanitized = hidModifierMask and 0xFF
        if (sanitized == heldKeyboardModifierMask) return emptyList()
        sealPendingMovementAndScrollLocked()
        heldKeyboardModifierMask = sanitized
        enqueueLocked(
            HidReportPacket(
                connectionGeneration,
                HidDescriptor.REPORT_ID_KEYBOARD,
                HidDescriptor.encodeKeyboardReport(heldKeyboardModifierMask, emptyList()),
                isCriticalTransition = true
            )
        )
        drainQueueLocked()
    }

    fun currentHeldKeyboardModifierMask(): Int = synchronized(lock) { heldKeyboardModifierMask }

    fun enqueueKeyStrokes(strokes: List<HidKeyStroke>): List<HidReportPacket> = synchronized(lock) {
        if (!isConnected || strokes.isEmpty()) return emptyList()
        sealPendingMovementAndScrollLocked()

        for (stroke in strokes) {
            val effectivePressMods = (stroke.modifierMask or heldKeyboardModifierMask) and 0xFF
            enqueueLocked(
                HidReportPacket(
                    connectionGeneration,
                    HidDescriptor.REPORT_ID_KEYBOARD,
                    HidDescriptor.encodeKeyboardReport(effectivePressMods, listOf(stroke.usageId)),
                    isCriticalTransition = true
                )
            )
            val releasePayload = if (heldKeyboardModifierMask == 0) {
                HidDescriptor.NEUTRAL_KEYBOARD_REPORT.copyOf()
            } else {
                HidDescriptor.encodeKeyboardReport(heldKeyboardModifierMask, emptyList())
            }
            enqueueLocked(
                HidReportPacket(
                    connectionGeneration,
                    HidDescriptor.REPORT_ID_KEYBOARD,
                    releasePayload,
                    isCriticalTransition = true
                )
            )
        }
        drainQueueLocked()
    }

    fun prepareControlledCleanupAndInvalidate(): Pair<Long, List<HidReportPacket>> = synchronized(lock) {
        val cleanupGen = connectionGeneration
        val shouldEmit = isConnected || mouseButtonMask != 0 || heldKeyboardModifierMask != 0
        val neutralReports = if (shouldEmit) {
            listOf(
                HidReportPacket(cleanupGen, HidDescriptor.REPORT_ID_MOUSE, HidDescriptor.NEUTRAL_MOUSE_REPORT.copyOf(), isCriticalTransition = true),
                HidReportPacket(cleanupGen, HidDescriptor.REPORT_ID_KEYBOARD, HidDescriptor.NEUTRAL_KEYBOARD_REPORT.copyOf(), isCriticalTransition = true)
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

    private fun sealPendingMovementOnlyLocked() {
        var remX = pendingMoveX
        var remY = pendingMoveY
        pendingMoveX = 0
        pendingMoveY = 0

        if (abs(remX) > HidDescriptor.MAX_SIGNED_AXIS || abs(remY) > HidDescriptor.MAX_SIGNED_AXIS) {
            movementSplitCount++
        }

        while (remX != 0 || remY != 0) {
            val stepX = remX.coerceIn(HidDescriptor.MIN_SIGNED_AXIS, HidDescriptor.MAX_SIGNED_AXIS)
            val stepY = remY.coerceIn(HidDescriptor.MIN_SIGNED_AXIS, HidDescriptor.MAX_SIGNED_AXIS)
            enqueueLocked(
                HidReportPacket(
                    generation = connectionGeneration,
                    reportId = HidDescriptor.REPORT_ID_MOUSE,
                    payload = HidDescriptor.encodeMouseReport(mouseButtonMask, stepX, stepY, 0),
                    isCriticalTransition = false
                )
            )
            remX -= stepX
            remY -= stepY
        }
    }

    private fun sealPendingMovementAndScrollLocked() {
        var remX = pendingMoveX
        var remY = pendingMoveY
        pendingMoveX = 0
        pendingMoveY = 0

        val arrowWheelSteps = scrollWheelAccumulator / WHEEL_DELTA_PER_NOTCH
        scrollWheelAccumulator %= WHEEL_DELTA_PER_NOTCH

        val touchWheelSteps = touchScrollAccumulator / TOUCH_SCROLL_DELTA_PER_NOTCH
        touchScrollAccumulator %= TOUCH_SCROLL_DELTA_PER_NOTCH

        var remWheelSteps = arrowWheelSteps + touchWheelSteps

        if (abs(remX) > HidDescriptor.MAX_SIGNED_AXIS || abs(remY) > HidDescriptor.MAX_SIGNED_AXIS) {
            movementSplitCount++
        }

        while (remX != 0 || remY != 0 || remWheelSteps != 0) {
            val stepX = remX.coerceIn(HidDescriptor.MIN_SIGNED_AXIS, HidDescriptor.MAX_SIGNED_AXIS)
            val stepY = remY.coerceIn(HidDescriptor.MIN_SIGNED_AXIS, HidDescriptor.MAX_SIGNED_AXIS)
            val stepW = remWheelSteps.coerceIn(HidDescriptor.MIN_SIGNED_AXIS, HidDescriptor.MAX_SIGNED_AXIS)

            enqueueLocked(
                HidReportPacket(
                    generation = connectionGeneration,
                    reportId = HidDescriptor.REPORT_ID_MOUSE,
                    payload = HidDescriptor.encodeMouseReport(mouseButtonMask, stepX, stepY, stepW),
                    isCriticalTransition = stepW != 0
                )
            )

            remX -= stepX
            remY -= stepY
            remWheelSteps -= stepW
        }
    }

    private fun enqueueLocked(packet: HidReportPacket) {
        if (outboundQueue.size >= maxQueueSize) {
            // NEVER evict critical button UP/DOWN, tap scroll or keyboard transitions!
            val dropIdx = outboundQueue.indexOfFirst { !it.isCriticalTransition }
            if (dropIdx >= 0) {
                outboundQueue.removeAt(dropIdx)
                droppedPacketCount++
            } else if (!packet.isCriticalTransition) {
                // Queue is full of critical transitions: drop incoming pure-movement packet rather than evicting a button UP
                droppedPacketCount++
                return
            }
            // If both queue and incoming packet are critical transitions, allow bounded burst so button UP is NEVER silently lost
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
        heldKeyboardModifierMask = 0
        pendingMoveX = 0
        pendingMoveY = 0
        scrollWheelAccumulator = 0
        touchScrollAccumulator = 0
        outboundQueue.clear()
    }

    companion object {
        const val DEFAULT_MAX_QUEUE_SIZE = 64
        const val WHEEL_DELTA_PER_NOTCH = 120
        const val TOUCH_SCROLL_DELTA_PER_NOTCH = 40
    }
}

package app.squigmatch.android.device

import app.squigmatch.shared.DeviceInfoDto
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class BluetoothLogicTest {
    @Test
    fun connectedFlagComesFromTheAddressesTheSystemReports() {
        val live = setOf("AA:BB:CC:DD:EE:01")
        assertEquals(true, btConnectedFlag(live, "aa:bb:cc:dd:ee:01"))
        assertEquals(false, btConnectedFlag(live, "AA:BB:CC:DD:EE:02"))
        assertEquals(false, btConnectedFlag(emptySet(), "AA:BB:CC:DD:EE:01"))
        assertNull(btConnectedFlag(null, "AA:BB:CC:DD:EE:01"))
    }

    @Test
    fun aFailedQueryIsUnknownNotDisconnected() {
        val m = PresenceMemory()
        assertNull(m.answer(null))                                   // nothing known yet: unknown
        assertEquals(setOf("A"), m.answer(setOf("A")))
        assertEquals(setOf("A"), m.answer(null))                     // one failed poll reuses the last good answer
        assertNull(m.answer(null))                                   // a second one is unknown again
        assertEquals(emptySet<String>(), m.answer(emptySet()))        // a real "nobody connected" is still believed
        assertEquals(emptySet<String>(), m.answer(null))
    }

    @Test
    fun aSwitchedOffBluetoothSelectionMovesToADeviceThatIsHere() {
        val off = SelCandidate("bt:aa", usable = true, offlineBluetooth = true)
        val usb = SelCandidate("/dev/1", usable = true, offlineBluetooth = false)
        assertEquals("/dev/1", moveOffOfflineBluetooth("bt:aa", listOf(off, usb)))
        assertEquals("bt:aa", moveOffOfflineBluetooth("bt:aa", listOf(off)))                      // nothing else here
        assertEquals("bt:aa", moveOffOfflineBluetooth("bt:aa", listOf(off, usb.copy(usable = false))))
        assertEquals("/dev/1", moveOffOfflineBluetooth("/dev/1", listOf(off, usb)))               // a present choice stays
        assertNull(moveOffOfflineBluetooth(null, listOf(off, usb)))
        assertEquals("bt:aa", moveOffOfflineBluetooth("bt:aa", listOf(off, usb), userPicked = true))   // chosen on purpose
    }

    @Test
    fun aUserPickEndsWhenDevicesAppearOrDisappear() {
        assertTrue(userPickStands(true, setOf("a", "bt"), setOf("a", "bt")))
        assertFalse(userPickStands(true, setOf("bt"), setOf("bt", "usb")))
        assertFalse(userPickStands(true, setOf("a", "bt"), setOf("bt")))
        assertFalse(userPickStands(false, setOf("a"), setOf("a")))
    }

    @Test
    fun aChangeOfConnectionStateIsADifferentScan() {
        val on = DeviceSig("bt:aa", true, "{}", true, true)
        assertFalse(sameDevices(listOf(on), listOf(on.copy(connected = false))))
        assertTrue(sameDevices(listOf(on), listOf(on.copy())))
    }

    private fun bytes(hex: String) = hex.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    /** The real BTR17 reply to get_user_eq_set_configuration: header ff 03 00 48, vendor 001d, command 0b05, 72 payload bytes. */
    private fun realReply(): ByteArray =
        bytes("ff 03 00 48 00 1d 0b 05") + ByteArray(0x48) { (it + 1).toByte().let { b -> if (b == 0xFF.toByte()) 0 else b } }

    private class FakeTransport(
        var openState: Boolean = true,
        var failWrites: Boolean = false,
        var failReads: Boolean = false,
    ) : DeviceTransport {
        val writes = AtomicInteger(0)
        val closes = AtomicInteger(0)

        override val isOpen: Boolean get() = openState

        override fun write(reportId: Int, payload: ByteArray) {
            if (failWrites) throw IOException("link error")
            writes.incrementAndGet()
        }

        override fun read(timeoutMs: Int): ByteArray? {
            if (failReads) throw IOException("read error")
            return byteArrayOf(0, 1, 2)
        }

        override fun close() {
            openState = false
            closes.incrementAndGet()
        }
    }

    @Test
    fun frameSizeIsEightPlusLengthPlusChecksum() {
        assertEquals(80, GaiaFrameSplitter.frameSize(0, 0x48))
        assertEquals(81, GaiaFrameSplitter.frameSize(1, 0x48))
        assertEquals(8, GaiaFrameSplitter.frameSize(0, 0))
    }

    @Test
    fun aWholeFrameComesOutAtOnce() {
        val frame = realReply()
        val out = GaiaFrameSplitter().feed(frame)
        assertEquals(1, out.size)
        assertArrayEquals(frame, out[0])
    }

    @Test
    fun aFrameSplitAcrossChunksWaitsForTheRest() {
        val frame = realReply()
        val s = GaiaFrameSplitter()
        assertTrue(s.feed(frame.copyOfRange(0, 3)).isEmpty())          // not even a whole header
        assertTrue(s.feed(frame.copyOfRange(3, 40)).isEmpty())
        assertEquals(40, s.pending)
        val out = s.feed(frame.copyOfRange(40, frame.size))
        assertEquals(1, out.size)
        assertArrayEquals(frame, out[0])
        assertEquals(0, s.pending)
    }

    @Test
    fun byteAtATimeStillGivesTheFrame() {
        val frame = realReply()
        val s = GaiaFrameSplitter()
        val all = frame.flatMap { s.feed(byteArrayOf(it)) }
        assertEquals(1, all.size)
        assertArrayEquals(frame, all[0])
    }

    @Test
    fun concatenatedFramesAreSeparated() {
        val a = realReply()
        val b = bytes("ff 03 00 02 00 1d 0b 00 00 01")   // len 2, no checksum: 10 bytes
        val c = bytes("ff 03 00 01 00 1d 0b 01 00")       // len 1, no checksum: 9 bytes
        val s = GaiaFrameSplitter()
        val out = s.feed(a + b + c.copyOfRange(0, 5))
        assertEquals(2, out.size)
        assertArrayEquals(a, out[0])
        assertArrayEquals(b, out[1])
        val rest = s.feed(c.copyOfRange(5, c.size))
        assertEquals(1, rest.size)
        assertArrayEquals(c, rest[0])
    }

    @Test
    fun theChecksumFlagAddsOneByte() {
        val frame = bytes("ff 03 01 02 00 1d 0b 00 aa bb cc")   // flags 1, len 2: 8 + 2 + 1 = 11 bytes
        val s = GaiaFrameSplitter()
        assertTrue(s.feed(frame.copyOfRange(0, 10)).isEmpty())   // the checksum byte is still missing
        val out = s.feed(frame.copyOfRange(10, 11))
        assertEquals(1, out.size)
        assertArrayEquals(frame, out[0])
    }

    @Test
    fun bytesBeforeTheSyncByteAreDropped() {
        val frame = bytes("ff 03 00 00 00 1d 0b 00")
        val out = GaiaFrameSplitter().feed(bytes("00 12 34") + frame)
        assertEquals(1, out.size)
        assertArrayEquals(frame, out[0])
    }

    @Test
    fun nonV3SyncBytesDoNotDesyncFrameParsing() {
        val frame = bytes("ff 03 00 02 00 1d 0b 00 11 22")
        val junk = bytes("ff 01 00 99 ff 02 ff")
        val s = GaiaFrameSplitter()
        val out = s.feed(junk + frame)
        assertEquals(1, out.size)
        assertArrayEquals(frame, out[0])
        assertEquals(0, s.pending)
    }

    @Test
    fun v4FrameAndLengthExtensionAreParsed() {
        val v4Short = bytes("ff 04 00 01 00 1d 0b 02 3f")
        val v4Ext = bytes("ff 04 02 00 02 00 1d 0b 00 11 22")
        val s = GaiaFrameSplitter()
        val out = s.feed(v4Short + v4Ext)
        assertEquals(2, out.size)
        assertArrayEquals(v4Short, out[0])
        assertArrayEquals(v4Ext, out[1])
        assertEquals(0, s.pending)
    }

    @Test
    fun legacyFramesAreCutAndJoinedByTheStream() {
        val one = bytes("ff 01 00 01 00 0a 84 19 00")
        val two = bytes("ff 01 00 02 00 0a 84 35 00 04")
        val s = GaiaFrameSplitter(legacy = true)
        assertEquals(0, s.feed(one.copyOf(5)).size)
        val out = s.feed(one.copyOfRange(5, one.size) + two)
        assertEquals(2, out.size)
        assertArrayEquals(one, out[0])
        assertArrayEquals(two, out[1])
        assertEquals(0, s.pending)
    }

    @Test
    fun standaloneNonV3PacketIsDiscarded() {
        val s = GaiaFrameSplitter()
        assertTrue(s.feed(bytes("ff 01 00 01 00 0a 83 00 00")).isEmpty())
        assertEquals(0, s.pending)
    }

    @Test
    fun trailingSyncByteSplitsAcrossChunksCleanly() {
        val frame = bytes("ff 03 00 00 00 1d 0b 00")
        val s = GaiaFrameSplitter()
        // First chunk ends with a false FF; next chunk reveals it is FF 01, then real FF 03 frame.
        assertTrue(s.feed(bytes("12 ff")).isEmpty())
        assertEquals(1, s.pending)
        val out = s.feed(bytes("01 00") + frame)
        assertEquals(1, out.size)
        assertArrayEquals(frame, out[0])
        assertEquals(0, s.pending)

        // Trailing FF followed by 03 completes the frame.
        assertTrue(s.feed(byteArrayOf(0xFF.toByte())).isEmpty())
        assertEquals(1, s.pending)
        val out2 = s.feed(frame.copyOfRange(1, frame.size))
        assertEquals(1, out2.size)
        assertArrayEquals(frame, out2[0])
    }

    @Test
    fun onlyTheLengthGivenIsUsedFromAChunk() {
        val frame = bytes("ff 03 00 00 00 1d 0b 00")
        val chunk = frame + bytes("ff ff ff")
        val s = GaiaFrameSplitter()
        val out = s.feed(chunk, frame.size)
        assertEquals(1, out.size)
        assertEquals(0, s.pending)
    }

    @Test
    fun noiseWithoutSyncIsDiscarded() {
        val s = GaiaFrameSplitter()
        assertTrue(s.feed(bytes("01 02 03")).isEmpty())
        assertEquals(0, s.pending)
    }

    // ------------------------------------------------------------------ transport selection & GATT rules

    private fun info(bt: String, supported: Boolean = true, audio: Boolean = false) =
        DeviceInfoDto(supported = supported, bt = bt, address = "40:ED:98:00:00:01", needsAudio = audio)

    @Test
    fun theTransportFollowsTheBtField() {
        assertEquals(BtKind.BLE, btKindOf("ble"))
        assertEquals(BtKind.SPP, btKindOf("spp"))
        assertEquals(BtKind.SPP, btKindOf("SPP"))
        assertNull(btKindOf(""))
        assertNull(btKindOf("usb"))
    }

    @Test
    fun aBluetoothTargetNeedsASupportedDeviceAnAddressAndAChannel() {
        val ble = btTargetOf(info("ble", audio = true), "40:ED:98:00:00:01")
        assertEquals(BtTarget("40:ED:98:00:00:01", BtKind.BLE, true), ble)
        assertEquals(BtTarget("AA:BB", BtKind.SPP, false), btTargetOf(info("spp"), "AA:BB"))
        assertNull(btTargetOf(info("ble", supported = false), "AA:BB"))   // BTR11: listed, never opened
        assertNull(btTargetOf(info(""), "AA:BB"))
        assertNull(btTargetOf(info("ble"), null))
        assertNull(btTargetOf(info("ble"), ""))
        assertNotNull(ble)
    }

    @Test
    fun theListNameCannotClashWithAUsbDeviceName() {
        assertEquals("bt:40:ed:98:00:00:01", btListName("40:ED:98:00:00:01"))
        assertTrue(btListName("AA:BB").startsWith("bt:"))
        assertEquals("Bluetooth 40:ED:98:00:00:01", bluetoothIdText("40:ED:98:00:00:01"))
    }

    @Test
    fun theBluetoothPermissionIsOnlyAskedForOnAndroid12AndUp() {
        assertTrue(needsBluetoothPermission(31, false))
        assertTrue(needsBluetoothPermission(36, false))
        assertFalse(needsBluetoothPermission(31, true))
        assertFalse(needsBluetoothPermission(30, false))
        assertFalse(needsBluetoothPermission(24, false))
    }

    @Test
    fun bluetoothDevicesAreListedOnlyWhenOptedInAndAllowed() {
        assertTrue(bluetoothActive(true, 34, true))
        assertFalse(bluetoothActive(false, 34, true))
        assertFalse(bluetoothActive(true, 34, false))
        assertTrue(bluetoothActive(true, 28, false))   // install-time permission on Android 11 and older
    }

    @Test
    fun gattAuthenticationFailuresExplainThePairingAndDoNotRetry() {
        assertTrue(gattStatusText(5)!!.contains("pairing"))
        assertTrue(gattStatusText(15)!!.contains("pairing"))
        assertTrue(isGattAuthFailure(5))
        assertTrue(isGattAuthFailure(15))
        assertFalse(isGattAuthFailure(133))
        assertFalse(isGattAuthFailure(8))
        assertFalse(isGattAuthFailure(0))
        assertNotNull(gattStatusText(133))
        assertNull(gattStatusText(0))
    }

    @Test
    fun bleWriteModeMatchesCharacteristicProperties() {
        assertEquals(BleWriteMode.DEFAULT, bleWriteModeForProperties(0x08))             // PROPERTY_WRITE
        assertEquals(BleWriteMode.DEFAULT, bleWriteModeForProperties(0x08 or 0x04))     // both -> prefer ACKed write
        assertEquals(BleWriteMode.NO_RESPONSE, bleWriteModeForProperties(0x04))         // write-no-response only
        assertEquals(BleWriteMode.DEFAULT, bleWriteModeForProperties(0))                // unspecified -> default
    }

    // ------------------------------------------------------------------ connection pool

    @Test
    fun poolReusesOpenTransportAcrossCloseAndReacquire() {
        val pool = TransportPool(idleTtlMs = 5_000L)
        try {
            val created = AtomicInteger(0)
            val underlying = FakeTransport()

            val first = pool.acquire("ble:aa:bb") {
                created.incrementAndGet()
                underlying
            }
            first.write(0, byteArrayOf(1))
            first.close()   // returns to pool, must not close underlying yet
            first.close()   // idempotent double close
            assertEquals(0, underlying.closes.get())
            assertEquals(1, pool.size)

            val second = pool.acquire("ble:aa:bb") {
                created.incrementAndGet()
                FakeTransport()
            }
            second.write(0, byteArrayOf(2))
            assertEquals(1, created.get())
            assertEquals(2, underlying.writes.get())
            second.close()
        } finally {
            pool.closeAll()
        }
    }

    @Test
    fun poolDiscardsOnWriteErrorReadErrorAndClosedUnderlying() {
        val pool = TransportPool(idleTtlMs = 5_000L)
        try {
            val brokenWrite = FakeTransport(failWrites = true)
            val lease1 = pool.acquire("ble:aa:bb") { brokenWrite }
            assertThrows(IOException::class.java) { lease1.write(0, byteArrayOf(1)) }
            assertEquals(1, brokenWrite.closes.get())
            assertEquals(0, pool.size)

            val brokenRead = FakeTransport(failReads = true)
            val lease2 = pool.acquire("ble:aa:bb") { brokenRead }
            assertThrows(IOException::class.java) { lease2.read(100) }
            assertEquals(1, brokenRead.closes.get())
            assertEquals(0, pool.size)

            val droppedMidSession = FakeTransport()
            val lease3 = pool.acquire("ble:aa:bb") { droppedMidSession }
            droppedMidSession.openState = false
            lease3.close()
            assertEquals(1, droppedMidSession.closes.get())
            assertEquals(0, pool.size)
        } finally {
            pool.closeAll()
        }
    }

    @Test
    fun poolReplacesStaleEntryAndSupportsExplicitDiscard() {
        val pool = TransportPool(idleTtlMs = 5_000L)
        try {
            val first = FakeTransport()
            val lease = pool.acquire("spp:11:22") { first }
            lease.close()

            // Underlying dropped while sitting idle in pool.
            first.openState = false
            val second = FakeTransport()
            val reacquired = pool.acquire("spp:11:22") { second }
            assertEquals(1, first.closes.get())
            reacquired.close()
            assertEquals(0, second.closes.get())

            pool.discard("spp:11:22")
            assertEquals(1, second.closes.get())
            assertEquals(0, pool.size)
        } finally {
            pool.closeAll()
        }
    }

    @Test
    fun poolExpiresIdleTransportAfterTtlAndCancelsTimerOnReacquire() {
        val pool = TransportPool(idleTtlMs = 80L)
        try {
            val t1 = FakeTransport()
            val lease1 = pool.acquire("ble:aa:bb") { t1 }
            lease1.close()

            // Reacquire quickly before TTL expires; old timer must be cancelled.
            Thread.sleep(30L)
            val lease2 = pool.acquire("ble:aa:bb") { FakeTransport() }
            Thread.sleep(90L)
            assertEquals(0, t1.closes.get())

            // Now release and let TTL expire.
            lease2.close()
            val deadline = System.currentTimeMillis() + 2_000L
            while (t1.closes.get() == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(15L)
            }
            assertEquals(1, t1.closes.get())
            assertEquals(0, pool.size)
        } finally {
            pool.closeAll()
        }
    }

    @Test
    fun evictAllAndCloseAllCleanUpTransports() {
        val pool = TransportPool(idleTtlMs = 5_000L)
        val t1 = FakeTransport()
        val t2 = FakeTransport()
        pool.acquire("ble:11") { t1 }.close()
        pool.acquire("spp:22") { t2 }.close()

        pool.evictAll()
        assertEquals(1, t1.closes.get())
        assertEquals(1, t2.closes.get())
        assertEquals(0, pool.size)
        assertFalse(pool.isClosed)

        // Pool remains usable after evictAll (e.g. Bluetooth toggled off then back on).
        val t3 = FakeTransport()
        pool.acquire("ble:11") { t3 }.close()
        assertEquals(1, pool.size)

        pool.closeAll()
        assertTrue(pool.isClosed)
        assertEquals(1, t3.closes.get())
        assertEquals(0, pool.size)
        assertThrows(IOException::class.java) { pool.acquire("ble:11") { FakeTransport() } }
    }

    @Test
    fun concurrentAcquireForSameKeyCreatesOnlyOnce() {
        val pool = TransportPool(idleTtlMs = 5_000L)
        val exec = Executors.newFixedThreadPool(4)
        try {
            val created = AtomicInteger(0)
            val start = CountDownLatch(1)
            val futures = (0 until 4).map {
                exec.submit<Unit> {
                    start.await()
                    val lease = pool.acquire("ble:same") {
                        created.incrementAndGet()
                        Thread.sleep(25L)
                        FakeTransport()
                    }
                    lease.close()
                }
            }
            start.countDown()
            futures.forEach { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, created.get())
            assertEquals(1, pool.size)
        } finally {
            exec.shutdownNow()
            pool.closeAll()
        }
    }

    @Test fun `a model with its own channel gets that one, others the usual order`() {
        val all = listOf("aa", "bb", "cc")
        assertEquals(listOf("bb", "aa", "cc"), preferredFirst(all, "BB") { it })
        assertEquals(all, preferredFirst(all, "") { it })
        assertEquals(all, preferredFirst(all, "zz") { it })
        val own = DeviceInfoDto(supported = true, bt = "ble", address = "40:ED:98:00:00:01", bleWriteUuid = "bb")
        assertEquals("bb", btTargetOf(own, "40:ED:98:00:00:01")?.commandUuid)
    }
}

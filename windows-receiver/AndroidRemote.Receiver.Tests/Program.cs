using System.Collections.Concurrent;
using System.Diagnostics;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using AndroidRemote.Receiver.Input;
using AndroidRemote.Receiver.Networking;
using AndroidRemote.Receiver.Services;
using Org.BouncyCastle.Crypto.Agreement.JPake;
using Org.BouncyCastle.Crypto.Digests;
using Org.BouncyCastle.Math;
using Org.BouncyCastle.Security;

namespace AndroidRemote.Receiver.Tests;

internal static class Program
{
    private static int _passed;
    private static int _failed;

    public static async Task<int> Main()
    {
        Console.WriteLine("=== AndroidRemote Phase D.2.1 Isolated Verification Suite ===");
        Console.WriteLine("Mode: 100% isolated loopback + simulated input injection (ZERO real desktop input)");
        Console.WriteLine();

        // Security tests S1 - S5
        await RunTestAsync("S1a: Pairing attempt exhaustion (3 wrong attempts -> invalidated, 4th rejected, explicit reactivation)", TestS1_AttemptExhaustionAsync);
        await RunTestAsync("S1b: Abandoned and concurrent pairing attempts cannot bypass global 3-attempt limit", TestS1_AbandonedAndConcurrentAsync);
        await RunTestAsync("S2a: Deterministic monotonic expiration for 60s, 120s, 180s + code regeneration invalidates old tx", TestS2_DeterministicExpirationsAsync);
        await RunTestAsync("S2b: Real elapsed-time pairing expiration over TLS", TestS2_RealElapsedTimeExpirationAsync);
        await RunTestAsync("S3: Device revocation terminates active session, rejects re-auth, preserves other devices, allows re-pairing", TestS3_RevocationAndRePairingAsync);
        await RunTestAsync("S4: Receiver certificate SPKI mismatch rejected before auth/input without replacing pin (Windows TLS harness)", TestS4_CertificateMismatchAsync);
        await RunTestAsync("S5a: Interrupted pairing (pre-PAKE, during local approval, local reject, malformed commit, pre-commit)", TestS5_InterruptedPairingBoundariesAsync);
        await RunTestAsync("S5b: Server commit succeeded but PAIR_COMPLETE lost -> authenticated reconnection recovers cleanly", TestS5_PostCommitLostCompleteRecoveryAsync);

        // Input recovery tests 1 - 21
        await RunTestAsync("R01: Successful mouse DOWN and UP", TestR01_MouseDownUpSuccess);
        await RunTestAsync("R02: Failed mouse DOWN is not tracked as held and never replayed", TestR02_FailedMouseDown);
        await RunTestAsync("R03: Successful DOWN followed by failed UP preserves pending release", TestR03_DownThenFailedUp);
        await RunTestAsync("R04: Successful bounded recovery of pending UP", TestR04_PendingUpRecoveryAsync);
        await RunTestAsync("R05: Repeated recovery failure stops after bounded attempts without busy looping", TestR05_BoundedRetryNoBusyLoopAsync);
        await RunTestAsync("R06: Click DOWN failure aborts without UP and without replay", TestR06_ClickDownFailure);
        await RunTestAsync("R07: Click DOWN success followed by UP failure schedules UP only (never replays click)", TestR07_ClickDownOkUpFail);
        await RunTestAsync("R08: Disconnect during held mouse button releases cleanly", TestR08_DisconnectHeldButton);
        await RunTestAsync("R09: Disconnect while release injection is restricted preserves pending cleanup", TestR09_DisconnectRestrictedRelease);
        await RunTestAsync("R10: Recovery completes automatically after Windows input becomes available", TestR10_RecoveryAfterUnblockAsync);
        await RunTestAsync("R11: No replay of failed clicks after unblocking", TestR11_NoFailedClickReplay);
        await RunTestAsync("R12: No replay of failed drag operations after reconnection", TestR12_NoFailedDragReplayAfterReconnect);
        await RunTestAsync("R13: Partial keyboard shortcut injection triggers immediate reverse KEYUP recovery", TestR13_PartialShortcutImmediateRecovery);
        await RunTestAsync("R14: Failed immediate modifier release retains pending KEYUP obligation", TestR14_FailedModifierReleasePending);
        await RunTestAsync("R15: Successful deferred modifier release clears pending KEYUP obligation", TestR15_DeferredModifierReleaseSuccessAsync);
        await RunTestAsync("R16: Session replacement isolates stale EndSession and flushes pending cleanup safely", TestR16_SessionReplacementIsolation);
        await RunTestAsync("R17: Simultaneous input processing and cleanup remains serialized and consistent", TestR17_ConcurrentInputAndCleanupAsync);
        await RunTestAsync("R18: Exclusive client ownership preserved (2nd device receives SERVER_BUSY|ACTIVE_CLIENT)", TestR18_ExclusiveOwnershipAsync);
        await RunTestAsync("R19: Normal mouse movement and scrolling regression over TLS", TestR19_MoveAndScrollRegressionAsync);
        await RunTestAsync("R20: High-frequency movement performance regression (10,000 MOVE ops)", TestR20_HighFrequencyMovePerformance);
        await RunTestAsync("R21: No interference with unrelated physical input (untracked Release sends 0 SendInput)", TestR21_NoUnrelatedPhysicalRelease);

        // Phase D.2.5.1 Stale-session & half-open TCP recovery tests
        await RunTestAsync("R22: Abrupt Wi-Fi loss / half-open TCP timeout cleans up stale session and held buttons", TestR22_HalfOpenTimeoutCleansStaleSessionAsync);
        await RunTestAsync("R23: Same authenticated phone replaces its own stale half-open session atomically after Wi-Fi recovery", TestR23_SameDeviceAuthenticatedStaleReplacementAsync);
        await RunTestAsync("R24: Genuinely different authorized device still receives SERVER_BUSY and cannot displace active client", TestR24_DifferentAuthorizedDeviceStillBusyAsync);
        await RunTestAsync("R25: Unauthorized device attempting session replacement is rejected with AUTH_FAIL|UNAUTHORIZED", TestR25_UnauthorizedDeviceCannotReplaceSessionAsync);
        await RunTestAsync("R26: Delayed cleanup from obsolete replaced session does not affect newer authenticated session", TestR26_DelayedObsoleteCleanupDoesNotAffectNewSessionAsync);
        await RunTestAsync("R27: Wi-Fi loss during persistent drag releases LEFT cleanly with zero stale input replay", TestR27_WifiLossDuringPersistentDragReleasesButtonAsync);

        // Phase D.5.1.1 Checkpoint D — Windows Internet Route Priority tests
        await RunTestAsync("D511-R1: Wi-Fi preferred over USB RNDIS, VPN preserved, backup & rollback exact", TestD511_R1_WifiPreferredOverUsbAndRollbackAsync);
        await RunTestAsync("D511-R2: Ethernet preferred over USB when Ethernet is home router", TestD511_R2_EthernetPreferredOverUsbAsync);
        await RunTestAsync("D511-R3: Missing default gateway or disconnected adapters safely refused", TestD511_R3_MissingGatewaySafelyRefusedAsync);
        await RunTestAsync("D511-R4: Multiple adapters select active primary deterministically", TestD511_R4_MultipleAdaptersDeterministicAsync);
        await RunTestAsync("D511-R5: Admin UAC cancellation aborts and rolls back partial metric change", TestD511_R5_AdminDenialRollbackAsync);
        await RunTestAsync("D511-R6: Netsh arguments strictly allowlist integer interface index and metric", TestD511_R6_SafeNetshArgumentsAsync);

        // Phase D.5.1.1 Checkpoint E — Windows Receiver Auto-Start tests
        await RunTestAsync("D511-S1: Startup manager enable/disable uses per-user HKCU store with exact quoting", TestD511_S1_StartupEnableDisableAsync);
        await RunTestAsync("D511-S2: Startup manager --minimized flag toggles cleanly without duplicate entries", TestD511_S2_StartupMinimizedToggleAsync);
        await RunTestAsync("D511-S3: Launch argument parser handles --minimized and custom TCP port cleanly", TestD511_S3_LaunchArgumentParserAsync);

        // Phase D.5.1.2 Checkpoint C — Ctrl & Shift Held Modifier tests over TLS
        await RunTestAsync("D512-M1: Ctrl-down -> click -> click -> Ctrl-up preserves exact FIFO order over TLS", TestD512_M1_CtrlMultiClickFifoOverTlsAsync);
        await RunTestAsync("D512-M2: Shift+click and Ctrl+Shift independent release work cleanly", TestD512_M2_ShiftAndCtrlShiftIndependentReleaseAsync);
        await RunTestAsync("D512-M3: Ctrl+A/C/V/X and Shift+Arrow with held modifiers emit zero duplicate DOWN/UP", TestD512_M3_ShortcutsWithHeldModifiersAsync);
        await RunTestAsync("D512-M4: Held modifier persists across mouse-button lock drag", TestD512_M4_ModifierHeldDuringMouseLockAsync);
        await RunTestAsync("D512-M5: Abrupt disconnect releases held Ctrl+Shift automatically with zero stuck keys", TestD512_M5_DisconnectReleasesHeldModifiersAsync);

        // Phase D.5.1.2.2 — Windows UAC Secure Desktop capability & desktop classification tests
        await RunTestAsync("D5122-U1: Desktop name classifier distinguishes Default, Winlogon (UAC) and Screen-saver", TestD5122_U1_DesktopClassifierAsync);
        await RunTestAsync("D5122-U2: Capability evaluator distinguishes Standard, Admin (Default only) and SYSTEM service (Winlogon)", TestD5122_U2_CapabilityEvaluatorAsync);
        await RunTestAsync("D5122-U3: Live process capability query runs safely without requiring elevation", TestD5122_U3_LiveCapabilityQueryAsync);
        await RunTestAsync("D5122-U4: BrokerInstallationValidator rejects portable/staging paths fail-closed", TestD5122_U4_BrokerValidatorFailClosedAsync);

        // Phase D.5.1.2.3 — Secure Input Service PoC tests
        await RunTestAsync("D5123-S1: BrokerIpcProtocol parses MOD, marks essential cleanup and rejects arbitrary commands", TestD5123_S1_BrokerModifierProtocolAsync);
        await RunTestAsync("D5123-S2: DesktopSwitchingInputInjector runs allowlisted input on windowless worker and disposes cleanly", TestD5123_S2_DesktopSwitchingInjectorAsync);
        await RunTestAsync("D5123-S3: WindowsInputServiceStatus queries SCM safely under standard user privileges", TestD5123_S3_ServiceStatusReadOnlyAsync);

        // Phase D.5.2.3 Stage A — ESP32-S3 Serial Discovery & Diagnostic Client tests (100% simulated)
        await RunTestAsync("D523A-1: Esp32ProtocolParser parses valid/non-neutral/unmounted STATUS and rejects malformed lines", TestD523A_1_StatusParserAsync);
        await RunTestAsync("D523A-2: Multi-candidate CH343 discovery skips busy/invalid ports, tolerates boot log noise and selects verified ESP32-S3", TestD523A_2_MultiCandidateDiscoveryAsync);
        await RunTestAsync("D523A-3: Mounted=0 or non-neutral HID state reported as VerifiedNotReady", TestD523A_3_NotReadyDetectionAsync);
        await RunTestAsync("D523A-4: Zero candidates and all-timeout candidates fail cleanly without throwing", TestD523A_4_NoCandidatesAndTimeoutsAsync);
        await RunTestAsync("D523A-5: CancellationToken aborts in-flight probe cleanly and disposes serial channel", TestD523A_5_CancellationAndDisposeAsync);
        await RunTestAsync("D523A-6: Stage A sends strictly PING/STATUS (zero HID input) and sorts COM ports numerically", TestD523A_6_ReadOnlyCommandsAndComOrderingAsync);

        // Phase D.5.2.3 Stage B — Optional ESP32-S3 Physical HID Mouse Movement Backend tests (100% simulated)
        await RunTestAsync("D523B-1: Movement fragmentation stays within [-127,+127] and conserves exact displacement", TestD523B_1_FragmentationAndConservationAsync);
        await RunTestAsync("D523B-2: Fractional delta accumulation preserves sub-pixel remainders accurately", TestD523B_2_FractionalAccumulationAsync);
        await RunTestAsync("D523B-3: Bounded coalescing prevents unbounded queues and Reset clears stale deltas", TestD523B_3_BoundedCoalescingAndResetAsync);
        await RunTestAsync("D523B-4: Exclusive movement ownership (zero duplicate/drop) while preserving Standard buttons, scroll & latched modifiers", TestD523B_4_ExclusiveOwnershipAndLatchedInputAsync);
        await RunTestAsync("D523B-5: Serial disconnect, timeout and ERR trigger immediate safe fallback to Standard", TestD523B_5_SerialFailureAndFallbackAsync);
        await RunTestAsync("D523B-6: Unmounted ESP32-S3 (mounted=0) refuses activation and keeps Standard default", TestD523B_6_UnmountedRefusesActivationAsync);

        Console.WriteLine();
        Console.WriteLine($"=== SUMMARY: PASSED={_passed}, FAILED={_failed}, TOTAL={_passed + _failed} ===");
        return _failed == 0 ? 0 : 1;
    }

    private static async Task RunTestAsync(string name, Func<Task> test)
    {
        try
        {
            await test();
            _passed++;
            Console.WriteLine($"[PASS] {name}");
        }
        catch (Exception ex)
        {
            _failed++;
            Console.WriteLine($"[FAIL] {name} -> {ex.Message}");
        }
    }

    private static Task RunTestAsync(string name, Action test) =>
        RunTestAsync(name, () => { test(); return Task.CompletedTask; });

    private static void AssertTrue(bool condition, string message)
    {
        if (!condition) throw new InvalidOperationException(message);
    }

    private static void AssertEqual<T>(T expected, T actual, string message)
    {
        if (!EqualityComparer<T>.Default.Equals(expected, actual))
            throw new InvalidOperationException($"{message} (expected={expected}, actual={actual})");
    }

    // ==================== SIMULATED INPUT INJECTOR ====================

    private sealed class SimulatedInputInjector : IInputInjector
    {
        private readonly object _lock = new();
        public bool FailAll { get; set; }
        public bool FailMouseDown { get; set; }
        public bool FailMouseUp { get; set; }
        public int FailWin32Error { get; set; } = 5;
        public Func<KeyStrokeStep[], InputInjectionResult>? CustomKeyHandler { get; set; }

        public int MoveCount { get; private set; }
        public int ScrollCount { get; private set; }
        public int TotalDeltaX { get; private set; }
        public int TotalDeltaY { get; private set; }
        public int TotalScrollDelta { get; private set; }
        public List<(MouseButton Button, bool Down, bool Succeeded)> MouseButtonEvents { get; } = new();
        public List<(KeyStrokeStep[] Steps, uint Accepted)> KeyEvents { get; } = new();

        public InputInjectionResult MoveCursorRelative(int dx, int dy)
        {
            if (FailAll) return new InputInjectionResult(0, 1, FailWin32Error);
            lock (_lock)
            {
                MoveCount++;
                TotalDeltaX += dx;
                TotalDeltaY += dy;
            }
            return new InputInjectionResult(1, 1, 0);
        }

        public InputInjectionResult ScrollVertical(int wheelDelta)
        {
            if (FailAll) return new InputInjectionResult(0, 1, FailWin32Error);
            lock (_lock)
            {
                ScrollCount++;
                TotalScrollDelta += wheelDelta;
            }
            return new InputInjectionResult(1, 1, 0);
        }

        public InputInjectionResult SetMouseButton(MouseButton button, bool down)
        {
            bool fail = FailAll || (down && FailMouseDown) || (!down && FailMouseUp);
            lock (_lock)
            {
                MouseButtonEvents.Add((button, down, !fail));
            }
            return fail ? new InputInjectionResult(0, 1, FailWin32Error) : new InputInjectionResult(1, 1, 0);
        }

        public InputInjectionResult SendKeySteps(ReadOnlySpan<KeyStrokeStep> steps)
        {
            KeyStrokeStep[] arr = steps.ToArray();
            InputInjectionResult res;
            if (CustomKeyHandler is not null)
            {
                res = CustomKeyHandler(arr);
            }
            else if (FailAll)
            {
                res = new InputInjectionResult(0, (uint)arr.Length, FailWin32Error);
            }
            else
            {
                res = new InputInjectionResult((uint)arr.Length, (uint)arr.Length, 0);
            }

            lock (_lock)
            {
                KeyEvents.Add((arr, res.AcceptedCount));
            }
            return res;
        }

        public InputInjectionResult SendUnicodeText(string text)
        {
            uint expected = (uint)(text.Length * 2);
            return FailAll
                ? new InputInjectionResult(0, expected, FailWin32Error)
                : new InputInjectionResult(expected, expected, 0);
        }
    }

    // ==================== ISOLATED TEST RECEIVER HARNESS ====================

    private sealed class IsolatedServerHarness : IAsyncDisposable
    {
        public string TempDir { get; }
        public string ReceiverId { get; }
        public ReceiverCertificateStore CertStore { get; }
        public AuthorizedDeviceStore DeviceStore { get; }
        public PairingSessionManager PairingManager { get; }
        public SimulatedInputInjector Injector { get; }
        public TcpRemoteServer Server { get; }
        public ConcurrentQueue<string> Logs { get; } = new();
        private readonly CancellationTokenSource _cts = new();
        private readonly Task _serverTask;

        public int Port => Server.BoundPort;

        public IsolatedServerHarness(
            Func<long>? tickProvider = null,
            long? tickFreq = null,
            string? receiverId = null,
            bool enableInputInjection = true,
            TimeSpan? inactivityTimeout = null)
        {
            TempDir = Path.Combine(Path.GetTempPath(), "AndroidRemote_D21_Test_" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(TempDir);
            ReceiverId = receiverId ?? Guid.NewGuid().ToString("D");
            CertStore = new ReceiverCertificateStore(TempDir, Logs.Enqueue);
            if (!CertStore.Initialize()) throw new InvalidOperationException("Failed to init test cert store: " + CertStore.LastError);
            DeviceStore = new AuthorizedDeviceStore(TempDir, Logs.Enqueue);
            PairingManager = new PairingSessionManager(Logs.Enqueue, tickProvider, tickFreq);
            Injector = new SimulatedInputInjector();
            Server = new TcpRemoteServer(
                port: 0,
                certificateStore: CertStore,
                authorizedDeviceStore: DeviceStore,
                pairingManager: PairingManager,
                logSink: Logs.Enqueue,
                receiverId: ReceiverId,
                enableInputInjection: enableInputInjection,
                inputInjector: Injector,
                inactivityTimeout: inactivityTimeout);
            _serverTask = Task.Run(() => Server.RunAsync(_cts.Token));

            var sw = Stopwatch.StartNew();
            while (!Server.IsListening && sw.ElapsedMilliseconds < 3000)
            {
                Thread.Sleep(10);
            }
            if (!Server.IsListening) throw new InvalidOperationException("Isolated TcpRemoteServer did not start.");
        }

        public async ValueTask DisposeAsync()
        {
            _cts.Cancel();
            try { await Task.WhenAny(_serverTask, Task.Delay(2000)); } catch { }
            CertStore.Dispose();
            _cts.Dispose();
            try { Directory.Delete(TempDir, recursive: true); } catch { }
        }
    }

    private sealed class TestDeviceIdentity : IDisposable
    {
        public string DeviceId { get; } = Guid.NewGuid().ToString("D");
        public string DeviceName { get; }
        public ECDsa Key { get; } = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        public byte[] SpkiBytes { get; }
        public string SpkiBase64 { get; }
        public string SpkiSha256Hex { get; }

        public TestDeviceIdentity(string name)
        {
            DeviceName = name;
            SpkiBytes = Key.ExportSubjectPublicKeyInfo();
            SpkiBase64 = Convert.ToBase64String(SpkiBytes);
            SpkiSha256Hex = Convert.ToHexString(SHA256.HashData(SpkiBytes)).ToLowerInvariant();
        }

        public string SignTranscript(byte[] transcript)
        {
            byte[] sig = Key.SignData(transcript, HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence);
            return Convert.ToBase64String(sig);
        }

        public void Dispose() => Key.Dispose();
    }

    private sealed class TlsClientConn : IDisposable
    {
        public TcpClient Tcp { get; }
        public SslStream Ssl { get; }
        public BoundedLineReader Reader { get; }
        public string ServerSpkiHex { get; private set; } = string.Empty;

        private TlsClientConn(TcpClient tcp, SslStream ssl)
        {
            Tcp = tcp;
            Ssl = ssl;
            Reader = new BoundedLineReader(ssl);
        }

        public static async Task<TlsClientConn> ConnectAsync(int port, string? expectedPinnedSpkiHex = null)
        {
            var tcp = new TcpClient { NoDelay = true };
            await tcp.ConnectAsync("127.0.0.1", port);
            string observedSpki = string.Empty;
            var ssl = new SslStream(tcp.GetStream(), false, (_, cert, _, _) =>
            {
                if (cert is null) return false;
                using var x509 = new X509Certificate2(cert);
                observedSpki = ReceiverCertificateStore.ComputeSpkiSha256Hex(x509);
                if (!string.IsNullOrEmpty(expectedPinnedSpkiHex))
                {
                    return string.Equals(observedSpki, expectedPinnedSpkiHex, StringComparison.OrdinalIgnoreCase);
                }
                return true;
            });
            try
            {
                await ssl.AuthenticateAsClientAsync(new SslClientAuthenticationOptions
                {
                    TargetHost = "AndroidRemote.Receiver",
                    EnabledSslProtocols = SslProtocols.Tls13 | SslProtocols.Tls12
                });
                return new TlsClientConn(tcp, ssl) { ServerSpkiHex = observedSpki };
            }
            catch
            {
                ssl.Dispose();
                tcp.Dispose();
                throw;
            }
        }

        public async Task SendLineAsync(string line)
        {
            byte[] b = Encoding.UTF8.GetBytes(line + "\n");
            await Ssl.WriteAsync(b);
            await Ssl.FlushAsync();
        }

        public async Task<string?> ReadLineAsync(int timeoutMs = 4000)
        {
            using var cts = new CancellationTokenSource(timeoutMs);
            return await Reader.ReadLineAsync(65536, cts.Token);
        }

        public void Dispose()
        {
            try { Ssl.Dispose(); } catch { }
            try { Tcp.Dispose(); } catch { }
        }
    }

    private static async Task<(bool Ok, string LastResponse, string ServerSpki)> RunPairingFlowAsync(
        int port,
        TestDeviceIdentity device,
        string codeDigits,
        PairingSessionManager? autoApproveManager = null,
        string? abortStage = null,
        bool rejectLocally = false,
        bool tamperCommit = false)
    {
        using var conn = await TlsClientConn.ConnectAsync(port);
        string serverSpki = conn.ServerSpkiHex;
        string devNameB64 = Convert.ToBase64String(Encoding.UTF8.GetBytes(device.DeviceName));
        await conn.SendLineAsync($"PAIR_INIT|{PairingCryptoHelper.ProtocolVersion}|{device.DeviceId}|{devNameB64}");

        // 1) Server sends PAIR_R1|ver|sessionId|txId|receiverId|machineNameB64|r1ServerEnc
        string? sr1Line = await conn.ReadLineAsync();
        if (sr1Line is null || !sr1Line.StartsWith("PAIR_R1|", StringComparison.Ordinal))
            return (false, sr1Line ?? "EOF", serverSpki);

        string[] sp = sr1Line.Split('|');
        string pairingSessionId = sp[2];
        string txId = sp[3];
        string receiverId = sp[4];
        string r1ServerEnc = sp[6];

        if (abortStage == "AFTER_R1") return (false, "ABORTED_AFTER_R1", serverSpki);

        var participant = new JPakeParticipant(
            PairingCryptoHelper.ClientParticipantId,
            codeDigits.ToCharArray(),
            JPakePrimeOrderGroups.NIST_3072,
            new Sha256Digest(),
            new SecureRandom());

        JPakeRound1Payload r1Client = participant.CreateRound1PayloadToSend();
        participant.ValidateRound1PayloadReceived(PairingCryptoHelper.DecodeRound1(PairingCryptoHelper.ServerParticipantId, r1ServerEnc));

        string r1ClientEnc = PairingCryptoHelper.EncodeRound1(r1Client);
        await conn.SendLineAsync($"PAIR_R1|{pairingSessionId}|{txId}|{r1ClientEnc}");

        // 2) Server sends PAIR_R2|sessionId|txId|r2ServerEnc
        string? sr2Line = await conn.ReadLineAsync();
        if (sr2Line is null || !sr2Line.StartsWith("PAIR_R2|", StringComparison.Ordinal))
            return (false, sr2Line ?? "EOF", serverSpki);

        if (abortStage == "AFTER_R2") return (false, "ABORTED_AFTER_R2", serverSpki);

        string r2ServerEnc = sr2Line.Split('|')[3];
        JPakeRound2Payload r2Client = participant.CreateRound2PayloadToSend();
        participant.ValidateRound2PayloadReceived(PairingCryptoHelper.DecodeRound2(PairingCryptoHelper.ServerParticipantId, r2ServerEnc));

        string r2ClientEnc = PairingCryptoHelper.EncodeRound2(r2Client);
        await conn.SendLineAsync($"PAIR_R2|{pairingSessionId}|{txId}|{r2ClientEnc}");

        // 3) Compute keying material, R3 MAC, channel binding HMAC, and ECDSA Proof-of-Possession
        BigInteger keyingMaterial = participant.CalculateKeyingMaterial();
        var (bindKey, commitKey) = PairingCryptoHelper.DerivePairingKeys(keyingMaterial, pairingSessionId, txId);
        JPakeRound3Payload r3Client = participant.CreateRound3PayloadToSend(keyingMaterial);
        string r3ClientEnc = PairingCryptoHelper.EncodeSignedBigInt(r3Client.MacTag);

        byte[] bindTranscript = PairingCryptoHelper.BuildClientBindTranscript(
            pairingSessionId, txId, receiverId, serverSpki, device.DeviceId, device.SpkiSha256Hex,
            r1ServerEnc, r1ClientEnc, r2ServerEnc, r2ClientEnc);
        string bindTagB64 = Convert.ToBase64String(PairingCryptoHelper.ComputeHmacSha256(bindKey, bindTranscript));

        byte[] popTranscript = PairingCryptoHelper.BuildProofOfPossessionTranscript(
            pairingSessionId, txId, receiverId, serverSpki, device.DeviceId, device.SpkiSha256Hex);
        string popSigB64 = device.SignTranscript(popTranscript);

        await conn.SendLineAsync($"PAIR_CLIENT_CONFIRM|{pairingSessionId}|{txId}|{r3ClientEnc}|{device.SpkiBase64}|{bindTagB64}|{popSigB64}");

        // 4) Expect PAIR_WAITING_APPROVAL
        string? waitLine = await conn.ReadLineAsync();
        if (waitLine is null || !waitLine.StartsWith("PAIR_WAITING_APPROVAL|", StringComparison.Ordinal))
            return (false, waitLine ?? "EOF", serverSpki);

        if (abortStage == "WHILE_WAITING_APPROVAL")
        {
            await Task.Delay(50);
            return (false, "ABORTED_WAITING_APPROVAL", serverSpki);
        }

        if (autoApproveManager is not null)
        {
            _ = Task.Run(async () =>
            {
                var sw = Stopwatch.StartNew();
                while (sw.ElapsedMilliseconds < 2000)
                {
                    if (autoApproveManager.GetStatusSnapshot().State == PairingUiState.PendingLocalApproval)
                    {
                        if (rejectLocally) autoApproveManager.RejectPendingPairing();
                        else autoApproveManager.ApprovePendingPairing();
                        return;
                    }
                    await Task.Delay(15);
                }
            });
        }

        // 5) Expect PAIR_AUTHORIZED
        string? authzLine = await conn.ReadLineAsync();
        if (authzLine is null || !authzLine.StartsWith("PAIR_AUTHORIZED|", StringComparison.Ordinal))
            return (false, authzLine ?? "EOF", serverSpki);

        if (abortStage == "BEFORE_COMMIT") return (false, "ABORTED_BEFORE_COMMIT", serverSpki);

        // 6) Send PAIR_COMMIT
        byte[] clientCommit = PairingCryptoHelper.BuildCommitTranscript(
            "ClientCommit", pairingSessionId, txId, receiverId, serverSpki, device.DeviceId, device.SpkiSha256Hex);
        byte[] tagBytes = PairingCryptoHelper.ComputeHmacSha256(commitKey, clientCommit);
        if (tamperCommit) tagBytes[0] ^= 0xFF;
        string commitTagB64 = Convert.ToBase64String(tagBytes);
        await conn.SendLineAsync($"PAIR_COMMIT|{pairingSessionId}|{txId}|{commitTagB64}");

        if (abortStage == "AFTER_COMMIT_DROP_COMPLETE")
        {
            await Task.Delay(120);
            return (false, "DROPPED_AFTER_COMMIT", serverSpki);
        }

        string? completeLine = await conn.ReadLineAsync();
        if (completeLine is null || !completeLine.StartsWith("PAIR_COMPLETE|", StringComparison.Ordinal))
            return (false, completeLine ?? "EOF", serverSpki);

        return (true, completeLine, serverSpki);
    }

    private static async Task<(bool Ok, string Response, TlsClientConn? Conn)> AuthenticateAsync(
        int port,
        TestDeviceIdentity device,
        string pinnedSpkiHex,
        bool keepOpen = false)
    {
        var conn = await TlsClientConn.ConnectAsync(port, pinnedSpkiHex);
        try
        {
            await conn.SendLineAsync("AUTH_START");
            string? challenge = await conn.ReadLineAsync();
            if (challenge is null || !challenge.StartsWith("AUTH_CHALLENGE|", StringComparison.Ordinal))
            {
                conn.Dispose();
                return (false, challenge ?? "EOF", null);
            }

            string[] cp = challenge.Split('|');
            string nonceB64 = cp[2];
            string receiverId = cp[3];
            byte[] transcript = PairingCryptoHelper.BuildAuthChallengeTranscript(pinnedSpkiHex, receiverId, device.DeviceId, nonceB64);
            string sigB64 = device.SignTranscript(transcript);

            await conn.SendLineAsync($"AUTH_RESPONSE|{PairingCryptoHelper.ProtocolVersion}|{device.DeviceId}|{sigB64}");
            string? resp = await conn.ReadLineAsync();
            bool ok = resp is not null && resp.StartsWith("AUTH_OK|", StringComparison.Ordinal);
            if (!ok || !keepOpen)
            {
                conn.Dispose();
                return (ok, resp ?? "EOF", null);
            }
            return (true, resp!, conn);
        }
        catch
        {
            conn.Dispose();
            throw;
        }
    }

    // ==================== SECURITY TESTS S1 - S5 ====================

    private static async Task TestS1_AttemptExhaustionAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: false);
        using var dev = new TestDeviceIdentity("TestPhone-S1");
        PairingStatusSnapshot snap = h.PairingManager.StartNewPairingSession();
        string wrongCode = snap.ActiveCode == "000" ? "001" : "000";

        for (int i = 1; i <= 3; i++)
        {
            var r = await RunPairingFlowAsync(h.Port, dev, wrongCode);
            AssertTrue(!r.Ok, $"Attempt {i} should fail");
            AssertTrue(r.LastResponse.Contains("INVALID_CODE") || r.LastResponse.Contains("ATTEMPTS_EXHAUSTED"),
                $"Unexpected response on attempt {i}: {r.LastResponse}");
        }

        // 4th attempt must be rejected immediately
        var r4 = await RunPairingFlowAsync(h.Port, dev, snap.ActiveCode!);
        AssertTrue(!r4.Ok, "4th attempt must be rejected even with old correct code");
        AssertTrue(r4.LastResponse.StartsWith("PAIR_FAIL|", StringComparison.Ordinal), $"Expected PAIR_FAIL, got {r4.LastResponse}");

        // Explicit local reactivation generates a valid new session
        PairingStatusSnapshot snap2 = h.PairingManager.StartNewPairingSession();
        AssertEqual(PairingUiState.WaitingForClient, snap2.State, "New session must be WaitingForClient");
        var rOk = await RunPairingFlowAsync(h.Port, dev, snap2.ActiveCode!, h.PairingManager);
        AssertTrue(rOk.Ok, $"Explicit reactivated pairing failed: {rOk.LastResponse}");
    }

    private static async Task TestS1_AbandonedAndConcurrentAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: false);
        using var dev = new TestDeviceIdentity("TestPhone-S1b");
        PairingStatusSnapshot snap = h.PairingManager.StartNewPairingSession();
        string wrongCode = snap.ActiveCode == "111" ? "222" : "111";

        // 1) Abandoned right after R2 (already consumed 1 attempt before Round 2 was sent)
        _ = await RunPairingFlowAsync(h.Port, dev, wrongCode, abortStage: "AFTER_R2");
        await Task.Delay(50);
        AssertEqual(2, h.PairingManager.GetStatusSnapshot().AttemptsRemaining, "Abandoned after R2 must consume 1 attempt");

        // 2) Launch 4 concurrent wrong attempts -> TransactionGate serializes/rejects concurrent callers with BUSY
        var tasks = Enumerable.Range(0, 4)
            .Select(_ => RunPairingFlowAsync(h.Port, dev, wrongCode))
            .ToArray();
        var results = await Task.WhenAll(tasks);
        AssertTrue(results.All(r => !r.Ok), "All concurrent wrong attempts must fail");
        AssertTrue(results.Any(r => r.LastResponse.Contains("BUSY")), "Concurrent callers must be rejected with BUSY");

        // 3) Exhaust any remaining sequential attempts until global budget reaches 0
        int safety = 0;
        while (h.PairingManager.GetStatusSnapshot().AttemptsRemaining > 0 && safety++ < 3)
        {
            var r = await RunPairingFlowAsync(h.Port, dev, wrongCode);
            AssertTrue(!r.Ok, "Remaining wrong attempt must fail");
        }
        AssertEqual(0, h.PairingManager.GetStatusSnapshot().AttemptsRemaining, "Global budget must be exhausted");
        AssertTrue(h.DeviceStore.GetAuthorizedDevices().Count == 0, "No unauthorized device may be stored");
    }

    private static async Task TestS2_DeterministicExpirationsAsync()
    {
        long fakeTicks = 1_000_000;
        const long freq = 1000; // 1 tick = 1 ms
        await using var h = new IsolatedServerHarness(() => Volatile.Read(ref fakeTicks), freq, enableInputInjection: false);
        using var dev = new TestDeviceIdentity("TestPhone-S2");

        foreach (int seconds in new[] { 60, 120, 180 })
        {
            h.PairingManager.ConfiguredDurationSeconds = seconds;
            PairingStatusSnapshot snap = h.PairingManager.StartNewPairingSession();
            AssertEqual(seconds, snap.ConfiguredDurationSeconds, $"Configured duration {seconds}s");
            AssertEqual(seconds, snap.RemainingSeconds, $"Remaining seconds {seconds}s");

            // Advance just before expiry -> still valid
            Interlocked.Add(ref fakeTicks, (seconds - 1) * 1000L);
            AssertEqual(PairingUiState.WaitingForClient, h.PairingManager.GetStatusSnapshot().State, $"Still active at {seconds - 1}s");

            // Advance past expiry -> expired and rejected over TLS
            Interlocked.Add(ref fakeTicks, 2000L);
            var r = await RunPairingFlowAsync(h.Port, dev, snap.ActiveCode!);
            AssertTrue(!r.Ok && r.LastResponse.Contains("EXPIRED"), $"Expected EXPIRED after {seconds}s, got {r.LastResponse}");
            AssertTrue(!h.PairingManager.ApprovePendingPairing(), "Expired session cannot be approved");
        }

        // Code regeneration invalidates previous transaction
        h.PairingManager.ConfiguredDurationSeconds = 120;
        PairingStatusSnapshot oldSnap = h.PairingManager.StartNewPairingSession();
        using var conn = await TlsClientConn.ConnectAsync(h.Port);
        string devNameB64 = Convert.ToBase64String(Encoding.UTF8.GetBytes(dev.DeviceName));
        await conn.SendLineAsync($"PAIR_INIT|{PairingCryptoHelper.ProtocolVersion}|{dev.DeviceId}|{devNameB64}");
        string? start = await conn.ReadLineAsync();
        AssertTrue(start is not null && start.StartsWith("PAIR_R1|", StringComparison.Ordinal), "Initial PAIR_R1 expected");
        string oldSessionId = start!.Split('|')[2];
        string oldTxId = start.Split('|')[3];

        // Regenerate new code while old tx is in progress
        _ = h.PairingManager.StartNewPairingSession();
        var dummyParticipant = new JPakeParticipant(PairingCryptoHelper.ClientParticipantId, oldSnap.ActiveCode!.ToCharArray(), JPakePrimeOrderGroups.NIST_3072, new Sha256Digest(), new SecureRandom());
        string r1Enc = PairingCryptoHelper.EncodeRound1(dummyParticipant.CreateRound1PayloadToSend());
        await conn.SendLineAsync($"PAIR_R1|{oldSessionId}|{oldTxId}|{r1Enc}");
        // Server will either reject during R2/confirm or invalidate session when checking local approval
        string? respAfterRegen = await conn.ReadLineAsync();
        AssertTrue(h.DeviceStore.GetAuthorizedDevices().Count == 0,
            $"Old tx must never authorize after code regeneration (resp={respAfterRegen})");
    }

    private static async Task TestS2_RealElapsedTimeExpirationAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: false);
        using var dev = new TestDeviceIdentity("TestPhone-S2Real");
        PairingStatusSnapshot snap = h.PairingManager.StartNewPairingSessionWithCustomDurationForTest(TimeSpan.FromMilliseconds(350));
        AssertEqual(PairingUiState.WaitingForClient, snap.State, "Real-time pairing should start active");

        await Task.Delay(500);
        var r = await RunPairingFlowAsync(h.Port, dev, snap.ActiveCode!);
        AssertTrue(!r.Ok && r.LastResponse.Contains("EXPIRED"), $"Real-time expiration expected EXPIRED, got {r.LastResponse}");
    }

    private static async Task TestS3_RevocationAndRePairingAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: false);
        using var devA = new TestDeviceIdentity("DeviceA");
        using var devB = new TestDeviceIdentity("DeviceB");

        // Pair DeviceA and DeviceB
        var snapA = h.PairingManager.StartNewPairingSession();
        var pairA = await RunPairingFlowAsync(h.Port, devA, snapA.ActiveCode!, h.PairingManager);
        AssertTrue(pairA.Ok, "Pair DeviceA failed: " + pairA.LastResponse);

        var snapB = h.PairingManager.StartNewPairingSession();
        var pairB = await RunPairingFlowAsync(h.Port, devB, snapB.ActiveCode!, h.PairingManager);
        AssertTrue(pairB.Ok, "Pair DeviceB failed: " + pairB.LastResponse);

        // Authenticate DeviceA and keep session active
        var authA = await AuthenticateAsync(h.Port, devA, pairA.ServerSpki, keepOpen: true);
        AssertTrue(authA.Ok && authA.Conn is not null, "Auth DeviceA failed");
        using (authA.Conn!)
        {
            AssertTrue(h.Server.HasActiveSession, "DeviceA should own active session");

            // Revoke DeviceA -> active session must close
            bool revoked = h.Server.RevokeDevice(devA.DeviceId);
            AssertTrue(revoked, "RevokeDevice(DeviceA) must return true");

            var sw = Stopwatch.StartNew();
            while (h.Server.HasActiveSession && sw.ElapsedMilliseconds < 2000) await Task.Delay(20);
            AssertTrue(!h.Server.HasActiveSession, "Active session of revoked DeviceA must terminate");
        }

        // Dar breve margen para que el bloque finally asíncrono libere _activeSession
        await Task.Delay(100);

        // Subsequent auth from DeviceA must be rejected
        var authA2 = await AuthenticateAsync(h.Port, devA, pairA.ServerSpki);
        AssertTrue(!authA2.Ok && authA2.Response.Contains("UNAUTHORIZED"), $"Revoked DeviceA must be rejected, got {authA2.Response}");

        // DeviceB remains completely unaffected
        var authB = await AuthenticateAsync(h.Port, devB, pairB.ServerSpki);
        AssertTrue(authB.Ok, $"DeviceB should still authenticate cleanly, got {authB.Response}");

        // Explicit re-pairing restores DeviceA
        var snapA2 = h.PairingManager.StartNewPairingSession();
        var rePairA = await RunPairingFlowAsync(h.Port, devA, snapA2.ActiveCode!, h.PairingManager);
        AssertTrue(rePairA.Ok, "Re-pairing DeviceA failed: " + rePairA.LastResponse);
        var authA3 = await AuthenticateAsync(h.Port, devA, rePairA.ServerSpki);
        AssertTrue(authA3.Ok, "Re-paired DeviceA must authenticate cleanly");
    }

    private static async Task TestS4_CertificateMismatchAsync()
    {
        string sharedReceiverId = Guid.NewGuid().ToString("D");
        await using var legitimate = new IsolatedServerHarness(receiverId: sharedReceiverId, enableInputInjection: false);
        await using var imposter = new IsolatedServerHarness(receiverId: sharedReceiverId, enableInputInjection: false);
        using var dev = new TestDeviceIdentity("TestPhone-S4");

        // Pair with legitimate receiver and pin its SPKI
        var snap = legitimate.PairingManager.StartNewPairingSession();
        var paired = await RunPairingFlowAsync(legitimate.Port, dev, snap.ActiveCode!, legitimate.PairingManager);
        AssertTrue(paired.Ok, "Legitimate pairing failed");
        string pinnedSpki = paired.ServerSpki;
        AssertTrue(!string.Equals(pinnedSpki, imposter.CertStore.SpkiSha256Hex, StringComparison.OrdinalIgnoreCase),
            "Imposter must have distinct SPKI");

        // Attempt to connect to imposter with strict SPKI pin -> TLS must fail BEFORE sending AUTH_RESPONSE or any input
        bool tlsRejected = false;
        try
        {
            await AuthenticateAsync(imposter.Port, dev, pinnedSpki);
        }
        catch (AuthenticationException)
        {
            tlsRejected = true;
        }
        AssertTrue(tlsRejected, "Imposter with mismatched SPKI must fail TLS pinning");
        AssertTrue(!imposter.Server.HasActiveSession, "Imposter must never obtain an authenticated session");
        AssertEqual(0, imposter.Injector.MoveCount, "No input may be sent to imposter");

        // Pin remains unchanged and legitimate receiver still authenticates cleanly
        var legitAuth = await AuthenticateAsync(legitimate.Port, dev, pinnedSpki);
        AssertTrue(legitAuth.Ok, "Legitimate receiver must still authenticate with preserved pin");
    }

    private static async Task TestS5_InterruptedPairingBoundariesAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: false);
        using var dev = new TestDeviceIdentity("TestPhone-S5");

        // 1) Abort after R1 (before PAKE confirmation)
        var s1 = h.PairingManager.StartNewPairingSession();
        _ = await RunPairingFlowAsync(h.Port, dev, s1.ActiveCode!, abortStage: "AFTER_R1");
        await Task.Delay(50);
        AssertEqual(0, h.DeviceStore.GetAuthorizedDevices().Count, "Abort after R1 must not authorize");

        // 2) Abort while waiting for local approval
        var s2 = h.PairingManager.StartNewPairingSession();
        _ = await RunPairingFlowAsync(h.Port, dev, s2.ActiveCode!, abortStage: "WHILE_WAITING_APPROVAL");
        await Task.Delay(80);
        AssertEqual(0, h.DeviceStore.GetAuthorizedDevices().Count, "Abort during local approval must not authorize");

        // 3) Local approval rejected by user
        var s3 = h.PairingManager.StartNewPairingSession();
        var rej = await RunPairingFlowAsync(h.Port, dev, s3.ActiveCode!, h.PairingManager, rejectLocally: true);
        AssertTrue(!rej.Ok && rej.LastResponse.Contains("REJECTED_BY_USER"), $"Expected REJECTED_BY_USER, got {rej.LastResponse}");
        AssertEqual(0, h.DeviceStore.GetAuthorizedDevices().Count, "Local rejection must not authorize");

        // 4) Abort after local approval, before PAIR_COMMIT
        var s4 = h.PairingManager.StartNewPairingSession();
        _ = await RunPairingFlowAsync(h.Port, dev, s4.ActiveCode!, h.PairingManager, abortStage: "BEFORE_COMMIT");
        await Task.Delay(80);
        AssertEqual(0, h.DeviceStore.GetAuthorizedDevices().Count, "Abort before PAIR_COMMIT must not authorize");

        // 5) Malformed commit HMAC tag
        var s5 = h.PairingManager.StartNewPairingSession();
        var badCommit = await RunPairingFlowAsync(h.Port, dev, s5.ActiveCode!, h.PairingManager, tamperCommit: true);
        AssertTrue(!badCommit.Ok && badCommit.LastResponse.Contains("INVALID_COMMIT"), $"Expected INVALID_COMMIT, got {badCommit.LastResponse}");
        AssertEqual(0, h.DeviceStore.GetAuthorizedDevices().Count, "Malformed commit must not authorize");
    }

    private static async Task TestS5_PostCommitLostCompleteRecoveryAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: false);
        using var dev = new TestDeviceIdentity("TestPhone-S5b");

        var s = h.PairingManager.StartNewPairingSession();
        var dropped = await RunPairingFlowAsync(h.Port, dev, s.ActiveCode!, h.PairingManager, abortStage: "AFTER_COMMIT_DROP_COMPLETE");
        AssertEqual("DROPPED_AFTER_COMMIT", dropped.LastResponse, "Simulated drop after commit");

        // Server persisted authorization; client recovers seamlessly through authenticated ECDSA reconnection
        AssertEqual(1, h.DeviceStore.GetAuthorizedDevices().Count, "Server should have persisted authorized device");
        var auth = await AuthenticateAsync(h.Port, dev, dropped.ServerSpki);
        AssertTrue(auth.Ok, $"Post-commit recovery via authenticated reconnect failed: {auth.Response}");
    }

    // ==================== INPUT RECOVERY TESTS R01 - R21 ====================

    private static void TestR01_MouseDownUpSuccess()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(1);

        AssertTrue(coord.PressMouseButton(1, MouseButton.Left, out _), "Press should succeed");
        AssertTrue(coord.IsMouseButtonSubmittedHeld(MouseButton.Left), "Left should be submitted held");
        AssertTrue(coord.ReleaseMouseButton(1, MouseButton.Left, out _), "Release should succeed");
        AssertTrue(!coord.IsMouseButtonSubmittedHeld(MouseButton.Left), "Left should no longer be held");
        AssertTrue(!coord.HasPendingCleanup, "No pending cleanup expected");
    }

    private static void TestR02_FailedMouseDown()
    {
        var inj = new SimulatedInputInjector { FailMouseDown = true };
        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(1);

        AssertTrue(!coord.PressMouseButton(1, MouseButton.Left, out int err), "Press should fail");
        AssertEqual(5, err, "Win32 error should propagate");
        AssertTrue(!coord.IsMouseButtonSubmittedHeld(MouseButton.Left), "Failed DOWN must NOT be marked held");
        AssertTrue(!coord.HasPendingCleanup, "Failed DOWN must NOT create pending release");

        // Unblock -> failed DOWN must never be replayed
        inj.FailMouseDown = false;
        coord.TryFlushPendingReleases();
        AssertEqual(1, inj.MouseButtonEvents.Count, "Failed DOWN must never be replayed");
    }

    private static void TestR03_DownThenFailedUp()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj, maxRecoveryAttempts: 2, retryBackoff: new[] { TimeSpan.FromMilliseconds(500) });
        coord.BeginSession(1);

        AssertTrue(coord.PressMouseButton(1, MouseButton.Left, out _), "DOWN should succeed");
        inj.FailMouseUp = true;
        AssertTrue(!coord.ReleaseMouseButton(1, MouseButton.Left, out _), "UP should fail");
        AssertTrue(coord.HasPendingMouseRelease(MouseButton.Left), "Pending release must be preserved");
        AssertTrue(!coord.IsMouseButtonSubmittedHeld(MouseButton.Left), "Submitted held cleared while pending release retained");
    }

    private static async Task TestR04_PendingUpRecoveryAsync()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj, retryBackoff: new[] { TimeSpan.FromMilliseconds(25) }, maxRecoveryAttempts: 10);
        coord.BeginSession(1);

        AssertTrue(coord.PressMouseButton(1, MouseButton.Right, out _), "DOWN should succeed");
        inj.FailMouseUp = true;
        AssertTrue(!coord.ReleaseMouseButton(1, MouseButton.Right, out _), "UP should fail");
        AssertTrue(coord.HasPendingMouseRelease(MouseButton.Right), "Pending release expected");

        // Unblock and wait for background recovery worker
        inj.FailMouseUp = false;
        var sw = Stopwatch.StartNew();
        while (coord.HasPendingCleanup && sw.ElapsedMilliseconds < 1000) await Task.Delay(15);
        AssertTrue(!coord.HasPendingCleanup, "Pending UP should be recovered by bounded worker");
        AssertTrue(coord.GetSnapshot().TotalRecoveredReleases >= 1, "Recovered counter should increment");
    }

    private static async Task TestR05_BoundedRetryNoBusyLoopAsync()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj, retryBackoff: new[] { TimeSpan.FromMilliseconds(10) }, maxRecoveryAttempts: 4);
        coord.BeginSession(1);

        AssertTrue(coord.PressMouseButton(1, MouseButton.Left, out _), "DOWN ok");
        inj.FailMouseUp = true;
        coord.ReleaseMouseButton(1, MouseButton.Left, out _);

        await Task.Delay(220);
        var snap = coord.GetSnapshot();
        AssertEqual(4, snap.TotalRecoveryAttempts, "Must stop after exact bounded attempt count");
        AssertTrue(!snap.IsRecoveryWorkerRunning, "Worker must exit after bounded attempts (no busy loop)");
        AssertTrue(coord.HasPendingMouseRelease(MouseButton.Left), "Pending obligation still retained for future opportunistic flush");
    }

    private static void TestR06_ClickDownFailure()
    {
        var inj = new SimulatedInputInjector { FailMouseDown = true };
        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(1);

        AssertTrue(!coord.ClickMouseButton(1, MouseButton.Left, out _), "Click should fail on DOWN");
        AssertEqual(1, inj.MouseButtonEvents.Count, "Must NOT emit UP when DOWN failed");
        AssertTrue(!coord.HasPendingCleanup, "No pending release after failed DOWN");
    }

    private static void TestR07_ClickDownOkUpFail()
    {
        var inj = new SimulatedInputInjector { FailMouseUp = true };
        using var coord = new InputRecoveryCoordinator(inj, retryBackoff: new[] { TimeSpan.FromMilliseconds(500) });
        coord.BeginSession(1);

        AssertTrue(!coord.ClickMouseButton(1, MouseButton.Left, out _), "Click should report failure when UP fails");
        AssertTrue(coord.HasPendingMouseRelease(MouseButton.Left), "Pending UP must be tracked");

        inj.FailMouseUp = false;
        int flushed = coord.TryFlushPendingReleases();
        AssertEqual(1, flushed, "Exactly 1 UP should flush");
        int downCount = inj.MouseButtonEvents.Count(e => e.Down);
        AssertEqual(1, downCount, "Click DOWN must NEVER be replayed");
    }

    private static void TestR08_DisconnectHeldButton()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(1);
        AssertTrue(coord.PressMouseButton(1, MouseButton.Middle, out _), "MMB DOWN ok");

        int released = coord.EndSession(1);
        AssertEqual(1, released, "EndSession should release 1 held button");
        AssertTrue(!coord.HasPendingCleanup, "No pending cleanup should remain");
    }

    private static void TestR09_DisconnectRestrictedRelease()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj, retryBackoff: new[] { TimeSpan.FromMilliseconds(500) });
        coord.BeginSession(1);
        AssertTrue(coord.PressMouseButton(1, MouseButton.Left, out _), "LEFT DOWN ok");

        inj.FailMouseUp = true;
        int released = coord.EndSession(1);
        AssertEqual(0, released, "Release failed while restricted");
        AssertTrue(coord.HasPendingMouseRelease(MouseButton.Left), "Cleanup obligation must survive disconnect");
    }

    private static async Task TestR10_RecoveryAfterUnblockAsync()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj, retryBackoff: new[] { TimeSpan.FromMilliseconds(20) }, maxRecoveryAttempts: 3);
        coord.BeginSession(1);
        coord.PressMouseButton(1, MouseButton.Left, out _);
        inj.FailAll = true;
        coord.EndSession(1);
        await Task.Delay(150); // Bounded burst exhausts while still blocked
        AssertTrue(coord.HasPendingMouseRelease(MouseButton.Left), "Still pending while blocked");

        // Windows input becomes available -> next Move opportunistically drains pending release!
        inj.FailAll = false;
        coord.BeginSession(2);
        AssertTrue(!coord.HasPendingCleanup, "BeginSession/activity must drain pending release once unblocked");
    }

    private static void TestR11_NoFailedClickReplay()
    {
        var inj = new SimulatedInputInjector { FailAll = true };
        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(1);

        AssertTrue(!coord.ClickMouseButton(1, MouseButton.Right, out _), "Click fails while blocked");
        inj.FailAll = false;
        coord.MoveCursorRelative(1, 5, 5);
        AssertEqual(1, inj.MouseButtonEvents.Count, "Failed click must NEVER be replayed when unblocked");
    }

    private static void TestR12_NoFailedDragReplayAfterReconnect()
    {
        var inj = new SimulatedInputInjector { FailAll = true };
        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(1);
        AssertTrue(!coord.PressMouseButton(1, MouseButton.Left, out _), "Drag DOWN fails");
        coord.EndSession(1);

        inj.FailAll = false;
        coord.BeginSession(2);
        AssertTrue(!coord.IsMouseButtonSubmittedHeld(MouseButton.Left), "Old failed drag must NOT be recreated");
        AssertEqual(1, inj.MouseButtonEvents.Count, "No extra DOWN emitted on reconnect");
    }

    private static void TestR13_PartialShortcutImmediateRecovery()
    {
        var inj = new SimulatedInputInjector();
        int call = 0;
        inj.CustomKeyHandler = steps =>
        {
            call++;
            if (call == 1) return new InputInjectionResult(2, (uint)steps.Length, 5); // Ctrl DOWN + C DOWN accepted, UPs failed
            return new InputInjectionResult((uint)steps.Length, (uint)steps.Length, 0); // Immediate recovery succeeds
        };

        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(1);
        AssertTrue(WindowsKeyboardInjector.TryBuildActionSteps("COPY", out var steps, out var label), "Build COPY");
        bool ok = coord.SendKeySequence(1, steps, label, out uint acc, out _, out _);
        AssertTrue(!ok && acc == 2, "Partial send should report false with accepted=2");
        AssertEqual(2, inj.KeyEvents.Count, "Immediate recovery call expected");
        AssertTrue(inj.KeyEvents[1].Steps.All(s => s.KeyUp), "Recovery must emit KEYUP only");
        AssertTrue(!coord.HasPendingCleanup, "Immediate recovery cleared pending keys");
    }

    private static void TestR14_FailedModifierReleasePending()
    {
        var inj = new SimulatedInputInjector();
        int call = 0;
        inj.CustomKeyHandler = steps =>
        {
            call++;
            if (call == 1) return new InputInjectionResult(1, (uint)steps.Length, 5); // Only Ctrl DOWN accepted
            return new InputInjectionResult(0, (uint)steps.Length, 5); // Immediate KEYUP also fails
        };

        using var coord = new InputRecoveryCoordinator(inj, retryBackoff: new[] { TimeSpan.FromMilliseconds(500) });
        coord.BeginSession(1);
        WindowsKeyboardInjector.TryBuildActionSteps("COPY", out var steps, out var label);
        coord.SendKeySequence(1, steps, label, out _, out _, out _);
        AssertEqual(1, coord.GetSnapshot().PendingKeyReleaseCount, "Unmatched Ctrl DOWN must remain pending");
    }

    private static async Task TestR15_DeferredModifierReleaseSuccessAsync()
    {
        var inj = new SimulatedInputInjector();
        int call = 0;
        bool unblock = false;
        inj.CustomKeyHandler = steps =>
        {
            call++;
            if (call == 1) return new InputInjectionResult(1, (uint)steps.Length, 5); // Ctrl DOWN only
            if (!unblock) return new InputInjectionResult(0, (uint)steps.Length, 5);
            return new InputInjectionResult((uint)steps.Length, (uint)steps.Length, 0);
        };

        using var coord = new InputRecoveryCoordinator(inj, retryBackoff: new[] { TimeSpan.FromMilliseconds(20) }, maxRecoveryAttempts: 10);
        coord.BeginSession(1);
        WindowsKeyboardInjector.TryBuildActionSteps("PASTE", out var steps, out var label);
        coord.SendKeySequence(1, steps, label, out _, out _, out _);
        AssertEqual(1, coord.GetSnapshot().PendingKeyReleaseCount, "Ctrl pending");

        unblock = true;
        var sw = Stopwatch.StartNew();
        while (coord.HasPendingCleanup && sw.ElapsedMilliseconds < 1000) await Task.Delay(15);
        AssertTrue(!coord.HasPendingCleanup, "Deferred modifier KEYUP must succeed after unblocking");
    }

    private static void TestR16_SessionReplacementIsolation()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(1);
        coord.PressMouseButton(1, MouseButton.Left, out _);

        // New session 2 takes ownership
        coord.BeginSession(2);
        AssertTrue(!coord.HasPendingCleanup, "Pending release from session 1 flushed on session 2 start");
        AssertTrue(coord.PressMouseButton(2, MouseButton.Right, out _), "Session 2 presses Right");

        // Late EndSession(1) from old session must NOT release session 2's Right button!
        int lateReleased = coord.EndSession(1);
        AssertEqual(0, lateReleased, "Stale EndSession(1) must be ignored");
        AssertTrue(coord.IsMouseButtonSubmittedHeld(MouseButton.Right), "Session 2's Right button must stay intact");
    }

    private static async Task TestR17_ConcurrentInputAndCleanupAsync()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj, retryBackoff: new[] { TimeSpan.FromMilliseconds(15) }, maxRecoveryAttempts: 5);
        coord.BeginSession(1);

        var t1 = Task.Run(() =>
        {
            for (int i = 0; i < 200; i++)
            {
                coord.MoveCursorRelative(1, 1, -1);
                coord.PressMouseButton(1, MouseButton.Left, out _);
                coord.ReleaseMouseButton(1, MouseButton.Left, out _);
            }
        });
        var t2 = Task.Run(() =>
        {
            for (int i = 0; i < 100; i++)
            {
                inj.FailMouseUp = (i % 3 == 0);
                coord.TryFlushPendingReleases("concurrent");
            }
            inj.FailMouseUp = false;
        });

        await Task.WhenAll(t1, t2);
        coord.EndSession(1);
        coord.TryFlushPendingReleases("final");
        AssertTrue(!coord.HasPendingCleanup, "Final state after concurrency must be clean");
    }

    private static async Task TestR18_ExclusiveOwnershipAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: true);
        using var dev1 = new TestDeviceIdentity("Owner1");
        using var dev2 = new TestDeviceIdentity("Second2");

        var s1 = h.PairingManager.StartNewPairingSession();
        var p1 = await RunPairingFlowAsync(h.Port, dev1, s1.ActiveCode!, h.PairingManager);
        var s2 = h.PairingManager.StartNewPairingSession();
        var p2 = await RunPairingFlowAsync(h.Port, dev2, s2.ActiveCode!, h.PairingManager);

        var a1 = await AuthenticateAsync(h.Port, dev1, p1.ServerSpki, keepOpen: true);
        AssertTrue(a1.Ok && a1.Conn is not null, "Owner1 must authenticate");
        using (a1.Conn!)
        {
            var a2 = await AuthenticateAsync(h.Port, dev2, p2.ServerSpki);
            AssertTrue(!a2.Ok && a2.Response == "SERVER_BUSY|ACTIVE_CLIENT", $"Second client expected SERVER_BUSY|ACTIVE_CLIENT, got {a2.Response}");
        }
    }

    private static async Task TestR19_MoveAndScrollRegressionAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: true);
        using var dev = new TestDeviceIdentity("RegressionPhone");
        var snap = h.PairingManager.StartNewPairingSession();
        var paired = await RunPairingFlowAsync(h.Port, dev, snap.ActiveCode!, h.PairingManager);
        var auth = await AuthenticateAsync(h.Port, dev, paired.ServerSpki, keepOpen: true);
        AssertTrue(auth.Ok && auth.Conn is not null, "Auth failed");

        using (TlsClientConn activeConn = auth.Conn!)
        {
            await activeConn.SendLineAsync("MOVE|12|-7");
            await activeConn.SendLineAsync("SCROLL|240");
            await activeConn.SendLineAsync("PING|check");
            string? pong = await activeConn.ReadLineAsync();
            AssertEqual("PONG|check", pong, "Expected PONG after MOVE and SCROLL");
        }

        AssertEqual(1, h.Injector.MoveCount, "1 MOVE expected");
        AssertEqual(12, h.Injector.TotalDeltaX, "dx=12 expected");
        AssertEqual(-7, h.Injector.TotalDeltaY, "dy=-7 expected");
        AssertEqual(1, h.Injector.ScrollCount, "1 SCROLL expected");
        AssertEqual(240, h.Injector.TotalScrollDelta, "wheelDelta=240 expected");
    }

    private static void TestR20_HighFrequencyMovePerformance()
    {
        var inj = new SimulatedInputInjector();
        int logCount = 0;
        using var coord = new InputRecoveryCoordinator(inj, _ => Interlocked.Increment(ref logCount));
        coord.BeginSession(1);

        const int iterations = 10_000;
        var sw = Stopwatch.StartNew();
        for (int i = 0; i < iterations; i++)
        {
            coord.MoveCursorRelative(1, 2, -1);
        }
        sw.Stop();

        double usPerOp = (sw.Elapsed.TotalMilliseconds * 1000.0) / iterations;
        Console.WriteLine($"       [PERF] {iterations} MOVE ops in {sw.Elapsed.TotalMilliseconds:F2} ms ({usPerOp:F3} us/op), logs={logCount}");
        AssertEqual(iterations, inj.MoveCount, "All 10,000 moves must execute");
        AssertEqual(0, logCount, "Zero per-event logs during high-frequency MOVE");
        AssertTrue(usPerOp < 50.0, $"High-frequency MOVE too slow: {usPerOp:F2} us/op");
    }

    private static void TestR21_NoUnrelatedPhysicalRelease()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(1);

        // Release a button that AndroidRemote never submitted DOWN for -> must NOT inject synthetic UP
        AssertTrue(coord.ReleaseMouseButton(1, MouseButton.Right, out _), "Release untracked returns true");
        AssertEqual(0, inj.MouseButtonEvents.Count, "Must NOT emit synthetic UP for untracked physical button");
    }

    private static async Task TestR22_HalfOpenTimeoutCleansStaleSessionAsync()
    {
        await using var h = new IsolatedServerHarness(
            enableInputInjection: true,
            inactivityTimeout: TimeSpan.FromMilliseconds(350));
        using var dev = new TestDeviceIdentity("HalfOpenPhone");
        var snap = h.PairingManager.StartNewPairingSession();
        var paired = await RunPairingFlowAsync(h.Port, dev, snap.ActiveCode!, h.PairingManager);

        // Keep client socket open silently without sending heartbeats (simulates abrupt Wi-Fi loss)
        var auth = await AuthenticateAsync(h.Port, dev, paired.ServerSpki, keepOpen: true);
        AssertTrue(auth.Ok && auth.Conn is not null, "Initial auth must succeed");
        using (auth.Conn!)
        {
            await auth.Conn!.SendLineAsync("BTN|L|D");
            await auth.Conn!.SendLineAsync("PING|alive");
            AssertEqual("PONG|alive", await auth.Conn!.ReadLineAsync(), "Expected PONG before Wi-Fi drop");
            AssertTrue(h.Server.IsMouseButtonHeld(MouseButton.Left), "LEFT must be held before timeout");

            // Wait for bounded inactivity timeout to detect half-open socket
            var sw = Stopwatch.StartNew();
            while (h.Server.HasActiveSession && sw.ElapsedMilliseconds < 2500)
            {
                await Task.Delay(40);
            }
            AssertTrue(!h.Server.HasActiveSession, "Half-open stale session must be released within bounded timeout");
            AssertTrue(!h.Server.IsMouseButtonHeld(MouseButton.Left), "Held LEFT button must be released after half-open timeout");
        }
    }

    private static async Task TestR23_SameDeviceAuthenticatedStaleReplacementAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: true);
        using var dev = new TestDeviceIdentity("SamePhone");
        var snap = h.PairingManager.StartNewPairingSession();
        var paired = await RunPairingFlowAsync(h.Port, dev, snap.ActiveCode!, h.PairingManager);

        // Session 1 stays open (simulating half-open socket after abrupt Wi-Fi loss)
        var s1 = await AuthenticateAsync(h.Port, dev, paired.ServerSpki, keepOpen: true);
        AssertTrue(s1.Ok && s1.Conn is not null, "Session 1 must authenticate");
        using (s1.Conn!)
        {
            await s1.Conn!.SendLineAsync("BTN|L|D");
            await s1.Conn!.SendLineAsync("PING|s1");
            AssertEqual("PONG|s1", await s1.Conn!.ReadLineAsync(), "Expected PONG on session 1");
            AssertTrue(h.Server.IsMouseButtonHeld(MouseButton.Left), "LEFT held on session 1");

            // Same phone recovers Wi-Fi and reconnects with fresh TLS + ECDSA signature
            var s2 = await AuthenticateAsync(h.Port, dev, paired.ServerSpki, keepOpen: true);
            AssertTrue(s2.Ok && s2.Conn is not null, $"Same authenticated device must replace stale session, got: {s2.Response}");
            using (s2.Conn!)
            {
                AssertTrue(!h.Server.IsMouseButtonHeld(MouseButton.Left), "Old held LEFT must be released before new session");
                await s2.Conn!.SendLineAsync("PING|s2");
                AssertEqual("PONG|s2", await s2.Conn!.ReadLineAsync(), "New session must respond to PING");
            }
        }
    }

    private static async Task TestR24_DifferentAuthorizedDeviceStillBusyAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: true);
        using var dev1 = new TestDeviceIdentity("PhoneA");
        using var dev2 = new TestDeviceIdentity("PhoneB");

        var p1 = await RunPairingFlowAsync(h.Port, dev1, h.PairingManager.StartNewPairingSession().ActiveCode!, h.PairingManager);
        var p2 = await RunPairingFlowAsync(h.Port, dev2, h.PairingManager.StartNewPairingSession().ActiveCode!, h.PairingManager);

        var a1 = await AuthenticateAsync(h.Port, dev1, p1.ServerSpki, keepOpen: true);
        AssertTrue(a1.Ok && a1.Conn is not null, "PhoneA must authenticate");
        using (a1.Conn!)
        {
            var a2 = await AuthenticateAsync(h.Port, dev2, p2.ServerSpki);
            AssertTrue(!a2.Ok && a2.Response == "SERVER_BUSY|ACTIVE_CLIENT", $"PhoneB must receive SERVER_BUSY|ACTIVE_CLIENT, got {a2.Response}");

            // Confirm PhoneA's session was NOT displaced
            await a1.Conn!.SendLineAsync("PING|still-owner");
            AssertEqual("PONG|still-owner", await a1.Conn!.ReadLineAsync(), "PhoneA must remain active owner");
        }
    }

    private static async Task TestR25_UnauthorizedDeviceCannotReplaceSessionAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: true);
        using var dev1 = new TestDeviceIdentity("TrustedPhone");
        using var rogue = new TestDeviceIdentity("RoguePhone");

        var p1 = await RunPairingFlowAsync(h.Port, dev1, h.PairingManager.StartNewPairingSession().ActiveCode!, h.PairingManager);
        var a1 = await AuthenticateAsync(h.Port, dev1, p1.ServerSpki, keepOpen: true);
        AssertTrue(a1.Ok && a1.Conn is not null, "TrustedPhone must authenticate");
        using (a1.Conn!)
        {
            var rogueAttempt = await AuthenticateAsync(h.Port, rogue, p1.ServerSpki);
            AssertTrue(!rogueAttempt.Ok && rogueAttempt.Response == "AUTH_FAIL|UNAUTHORIZED",
                $"Unauthorized device must receive AUTH_FAIL|UNAUTHORIZED, got {rogueAttempt.Response}");

            await a1.Conn!.SendLineAsync("PING|trusted-intact");
            AssertEqual("PONG|trusted-intact", await a1.Conn!.ReadLineAsync(), "TrustedPhone must remain intact");
        }
    }

    private static async Task TestR26_DelayedObsoleteCleanupDoesNotAffectNewSessionAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: true);
        using var dev = new TestDeviceIdentity("FencedPhone");
        var paired = await RunPairingFlowAsync(h.Port, dev, h.PairingManager.StartNewPairingSession().ActiveCode!, h.PairingManager);

        var s1 = await AuthenticateAsync(h.Port, dev, paired.ServerSpki, keepOpen: true);
        AssertTrue(s1.Ok && s1.Conn is not null, "Session 1 must authenticate");
        var s2 = await AuthenticateAsync(h.Port, dev, paired.ServerSpki, keepOpen: true);
        AssertTrue(s2.Ok && s2.Conn is not null, "Session 2 must replace session 1");

        // Close obsolete session 1 AFTER session 2 is already active and holding a button
        using (s2.Conn!)
        {
            await s2.Conn!.SendLineAsync("BTN|R|D");
            await s2.Conn!.SendLineAsync("PING|before-s1-dispose");
            AssertEqual("PONG|before-s1-dispose", await s2.Conn!.ReadLineAsync(), "Session 2 alive");

            s1.Conn!.Dispose();
            await Task.Delay(120);

            AssertTrue(h.Server.HasActiveSession, "Session 2 must still be active after delayed s1 cleanup");
            AssertTrue(h.Server.IsMouseButtonHeld(MouseButton.Right), "Session 2 RIGHT button must not be cleared by obsolete s1 cleanup");
            await s2.Conn!.SendLineAsync("PING|after-s1-dispose");
            AssertEqual("PONG|after-s1-dispose", await s2.Conn!.ReadLineAsync(), "Session 2 must still respond after s1 cleanup");
        }
    }

    private static async Task TestR27_WifiLossDuringPersistentDragReleasesButtonAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: true);
        using var dev = new TestDeviceIdentity("DragPhone");
        var paired = await RunPairingFlowAsync(h.Port, dev, h.PairingManager.StartNewPairingSession().ActiveCode!, h.PairingManager);

        var s1 = await AuthenticateAsync(h.Port, dev, paired.ServerSpki, keepOpen: true);
        AssertTrue(s1.Ok && s1.Conn is not null, "Session 1 must authenticate");
        using (s1.Conn!)
        {
            await s1.Conn!.SendLineAsync("BTN|L|D");
            await s1.Conn!.SendLineAsync("MOVE|15|10");
            await s1.Conn!.SendLineAsync("PING|drag-active");
            AssertEqual("PONG|drag-active", await s1.Conn!.ReadLineAsync(), "Drag active");
            int movesBeforeDrop = h.Injector.MoveCount;

            // Abrupt Wi-Fi recovery reconnects same phone
            var s2 = await AuthenticateAsync(h.Port, dev, paired.ServerSpki, keepOpen: true);
            AssertTrue(s2.Ok && s2.Conn is not null, "Reconnect must succeed");
            using (s2.Conn!)
            {
                AssertTrue(!h.Server.IsMouseButtonHeld(MouseButton.Left), "Persistent drag button must be released on reconnect");
                AssertEqual(movesBeforeDrop, h.Injector.MoveCount, "Zero stale MOVE replay on reconnect");
                await s2.Conn!.SendLineAsync("PING|clean");
                AssertEqual("PONG|clean", await s2.Conn!.ReadLineAsync(), "Clean session verified");
            }
        }
    }

    private sealed class FakeAdapterProvider : INetworkAdapterSnapshotProvider
    {
        private readonly IReadOnlyList<NetworkAdapterDescriptor> _adapters;
        public FakeAdapterProvider(params NetworkAdapterDescriptor[] adapters) => _adapters = adapters;
        public IReadOnlyList<NetworkAdapterDescriptor> GetAdapters() => _adapters;
    }

    private sealed class FakeMetricExecutor : IMetricCommandExecutor
    {
        public List<(int Index, int? Metric)> Calls { get; } = new();
        public int? CancelOnCallNumber { get; set; }

        public Task<(bool Succeeded, bool WasCancelledByUser, string ErrorDetail)> SetInterfaceMetricAsync(
            int ipv4InterfaceIndex,
            int? metricOrNullForAutomatic,
            CancellationToken cancellationToken)
        {
            int callNo = Calls.Count + 1;
            Calls.Add((ipv4InterfaceIndex, metricOrNullForAutomatic));
            if (CancelOnCallNumber == callNo)
            {
                return Task.FromResult((false, true, "Permiso de administrador cancelado por el usuario."));
            }
            return Task.FromResult((true, false, string.Empty));
        }
    }

    private static async Task TestD511_R1_WifiPreferredOverUsbAndRollbackAsync()
    {
        string tmpDir = Path.Combine(Path.GetTempPath(), "AndroidRemote-D511-R1-" + Guid.NewGuid().ToString("N"));
        try
        {
            var provider = new FakeAdapterProvider(
                new NetworkAdapterDescriptor("{wifi-1}", 12, "Wi-Fi", "Intel Wi-Fi 6E AX211", System.Net.NetworkInformation.NetworkInterfaceType.Wireless80211, true, true, "192.168.1.50", 25, false),
                new NetworkAdapterDescriptor("{usb-1}", 18, "Ethernet 3", "Remote NDIS based Internet Sharing Device", System.Net.NetworkInformation.NetworkInterfaceType.Ethernet, true, true, "10.223.195.21", null, true),
                new NetworkAdapterDescriptor("{vpn-1}", 22, "WireGuard Tunnel", "WireGuard Tunnel Adapter", System.Net.NetworkInformation.NetworkInterfaceType.Tunnel, true, true, "10.8.0.2", 5, false)
            );
            var exec = new FakeMetricExecutor();
            var mgr = new WindowsInternetPriorityManager(tmpDir, provider, exec);

            RoutePolicyPlan plan = mgr.BuildPolicyPlan();
            AssertTrue(plan.CanApply, "Plan should be ready when Wi-Fi and USB RNDIS are active");
            AssertEqual(12, plan.PrimaryAdapter!.Ipv4InterfaceIndex, "Wi-Fi should be selected as primary");
            AssertEqual(18, plan.UsbAdapter!.Ipv4InterfaceIndex, "USB RNDIS should be selected as secondary fallback");
            AssertEqual(1, plan.PreservedVpnAdapters.Count, "VPN adapter must be detected and preserved untouched");

            RouteOperationResult applyRes = await mgr.ApplyPreferHomeInternetAsync();
            AssertTrue(applyRes.Succeeded, "Apply should succeed");
            AssertEqual(2, exec.Calls.Count, "Exactly 2 interfaces should be updated (never VPN)");
            AssertEqual((12, WindowsInternetPriorityManager.PreferredPrimaryMetric), exec.Calls[0], "Primary Wi-Fi metric should be 10");
            AssertEqual((18, WindowsInternetPriorityManager.SecondaryUsbFallbackMetric), exec.Calls[1], "USB fallback metric should be 250");
            AssertTrue(mgr.LoadBackup() is not null, "Backup must be persisted");

            RouteOperationResult restoreRes = await mgr.RestorePreviousPolicyAsync();
            AssertTrue(restoreRes.Succeeded, "Restore should succeed");
            AssertEqual(4, exec.Calls.Count, "Restore should revert both interfaces");
            AssertEqual((12, 25), exec.Calls[2], "Wi-Fi must restore exact previous metric 25");
            AssertEqual((18, null), exec.Calls[3], "USB must restore automatic metric");
            AssertTrue(mgr.LoadBackup() is null, "Backup should be removed after clean restore");
        }
        finally
        {
            if (Directory.Exists(tmpDir)) Directory.Delete(tmpDir, true);
        }
    }

    private static Task TestD511_R2_EthernetPreferredOverUsbAsync()
    {
        var provider = new FakeAdapterProvider(
            new NetworkAdapterDescriptor("{eth-1}", 7, "Ethernet", "Realtek PCIe GbE Family Controller", System.Net.NetworkInformation.NetworkInterfaceType.Ethernet, true, true, "192.168.1.10", 15, false),
            new NetworkAdapterDescriptor("{usb-1}", 19, "Ethernet 4", "Remote NDIS Compatible Device", System.Net.NetworkInformation.NetworkInterfaceType.Ethernet, true, true, "10.223.195.21", null, true)
        );
        var mgr = new WindowsInternetPriorityManager(Path.GetTempPath(), provider, new FakeMetricExecutor());
        RoutePolicyPlan plan = mgr.BuildPolicyPlan();
        AssertTrue(plan.CanApply, "Ethernet + USB RNDIS plan should be ready");
        AssertEqual(7, plan.PrimaryAdapter!.Ipv4InterfaceIndex, "Ethernet should be selected as home router primary");
        AssertEqual(19, plan.UsbAdapter!.Ipv4InterfaceIndex, "USB RNDIS should be secondary");
        return Task.CompletedTask;
    }

    private static Task TestD511_R3_MissingGatewaySafelyRefusedAsync()
    {
        var provider = new FakeAdapterProvider(
            new NetworkAdapterDescriptor("{wifi-down}", 12, "Wi-Fi", "Intel Wi-Fi", System.Net.NetworkInformation.NetworkInterfaceType.Wireless80211, false, false, null, null, true),
            new NetworkAdapterDescriptor("{wifi-nogw}", 13, "Wi-Fi 2", "USB Wi-Fi", System.Net.NetworkInformation.NetworkInterfaceType.Wireless80211, true, false, "169.254.1.2", null, true),
            new NetworkAdapterDescriptor("{usb-1}", 18, "Ethernet 3", "Remote NDIS based Internet Sharing Device", System.Net.NetworkInformation.NetworkInterfaceType.Ethernet, true, true, "10.223.195.21", null, true)
        );
        var mgr = new WindowsInternetPriorityManager(Path.GetTempPath(), provider, new FakeMetricExecutor());
        RoutePolicyPlan plan = mgr.BuildPolicyPlan();
        AssertTrue(!plan.CanApply, "Must refuse applying when no primary home adapter has a default gateway");
        AssertEqual("NO_PRIMARY_HOME_ADAPTER_WITH_GATEWAY", plan.ReasonCode, "Reason code should report missing primary gateway");
        return Task.CompletedTask;
    }

    private static Task TestD511_R4_MultipleAdaptersDeterministicAsync()
    {
        var provider = new FakeAdapterProvider(
            new NetworkAdapterDescriptor("{wifi-a}", 15, "Wi-Fi 2", "USB Wi-Fi Adapter", System.Net.NetworkInformation.NetworkInterfaceType.Wireless80211, true, true, "192.168.1.90", 40, false),
            new NetworkAdapterDescriptor("{wifi-b}", 9, "Wi-Fi", "Intel Wi-Fi 6E", System.Net.NetworkInformation.NetworkInterfaceType.Wireless80211, true, true, "192.168.1.50", 20, false),
            new NetworkAdapterDescriptor("{usb-1}", 21, "Ethernet 5", "Android USB NCM", System.Net.NetworkInformation.NetworkInterfaceType.Ethernet, true, true, "10.223.195.21", null, true)
        );
        var mgr = new WindowsInternetPriorityManager(Path.GetTempPath(), provider, new FakeMetricExecutor());
        RoutePolicyPlan plan = mgr.BuildPolicyPlan();
        AssertTrue(plan.CanApply, "Plan should resolve deterministically with multiple Wi-Fi adapters");
        AssertEqual(9, plan.PrimaryAdapter!.Ipv4InterfaceIndex, "Lower-metric active Wi-Fi should be chosen deterministically");
        return Task.CompletedTask;
    }

    private static async Task TestD511_R5_AdminDenialRollbackAsync()
    {
        string tmpDir = Path.Combine(Path.GetTempPath(), "AndroidRemote-D511-R5-" + Guid.NewGuid().ToString("N"));
        try
        {
            var provider = new FakeAdapterProvider(
                new NetworkAdapterDescriptor("{wifi-1}", 12, "Wi-Fi", "Intel Wi-Fi", System.Net.NetworkInformation.NetworkInterfaceType.Wireless80211, true, true, "192.168.1.50", 30, false),
                new NetworkAdapterDescriptor("{usb-1}", 18, "Ethernet 3", "Remote NDIS based Internet Sharing Device", System.Net.NetworkInformation.NetworkInterfaceType.Ethernet, true, true, "10.223.195.21", null, true)
            );
            var exec = new FakeMetricExecutor { CancelOnCallNumber = 2 };
            var mgr = new WindowsInternetPriorityManager(tmpDir, provider, exec);

            RouteOperationResult res = await mgr.ApplyPreferHomeInternetAsync();
            AssertTrue(!res.Succeeded, "Should fail when 2nd UAC prompt is cancelled");
            AssertEqual("ADMIN_ELEVATION_DECLINED", res.ReasonCode, "Should report UAC denial clearly");
            AssertEqual(3, exec.Calls.Count, "Should immediately roll back primary adapter metric on partial failure");
            AssertEqual((12, 30), exec.Calls[2], "Rollback should restore primary adapter metric 30");
        }
        finally
        {
            if (Directory.Exists(tmpDir)) Directory.Delete(tmpDir, true);
        }
    }

    private static Task TestD511_R6_SafeNetshArgumentsAsync()
    {
        AssertEqual("interface ipv4 set interface 12 metric=10", WindowsInternetPriorityManager.BuildSafeNetshArguments(12, 10), "Metric args must be strictly integer");
        AssertEqual("interface ipv4 set interface 18 metric=automatic", WindowsInternetPriorityManager.BuildSafeNetshArguments(18, null), "Automatic metric args");
        bool threw = false;
        try { WindowsInternetPriorityManager.BuildSafeNetshArguments(0, 10); } catch (ArgumentOutOfRangeException) { threw = true; }
        AssertTrue(threw, "Non-positive interface index must be rejected");
        return Task.CompletedTask;
    }

    private sealed class InMemoryStartupRegistryStore : IStartupRegistryStore
    {
        public Dictionary<string, string> Values { get; } = new(StringComparer.OrdinalIgnoreCase);
        public string? ReadRunValue(string valueName) => Values.TryGetValue(valueName, out var v) ? v : null;
        public void WriteRunValue(string valueName, string commandLine) => Values[valueName] = commandLine;
        public void DeleteRunValue(string valueName) => Values.Remove(valueName);
    }

    private static Task TestD511_S1_StartupEnableDisableAsync()
    {
        var store = new InMemoryStartupRegistryStore();
        var mgr = new WindowsStartupManager(store, () => @"C:\Program Files\AndroidRemote\AndroidRemote.Receiver.exe");

        AssertTrue(!mgr.IsEnabled(), "Auto-start must be disabled by default");

        var enableRes = mgr.SetEnabled(enabled: true, startMinimized: false);
        AssertTrue(enableRes.Succeeded, "Enable auto-start should succeed");
        AssertTrue(mgr.IsEnabled(), "Auto-start should report enabled");
        AssertTrue(!mgr.IsMinimizedConfigured(), "Minimized should be false when not requested");
        AssertEqual("\"C:\\Program Files\\AndroidRemote\\AndroidRemote.Receiver.exe\"", store.Values[WindowsStartupManager.DefaultValueName], "Path with spaces must be quoted");

        var disableRes = mgr.SetEnabled(enabled: false, startMinimized: false);
        AssertTrue(disableRes.Succeeded, "Disable auto-start should succeed");
        AssertTrue(!mgr.IsEnabled(), "Auto-start must be disabled after removal");
        AssertEqual(0, store.Values.Count, "Registry entry must be cleanly removed");
        return Task.CompletedTask;
    }

    private static Task TestD511_S2_StartupMinimizedToggleAsync()
    {
        var store = new InMemoryStartupRegistryStore();
        var mgr = new WindowsStartupManager(store, () => @"D:\AndroidRemote\AndroidRemote.Receiver.exe");

        AssertTrue(mgr.SetEnabled(enabled: true, startMinimized: true).Succeeded, "Enable minimized should succeed");
        AssertTrue(mgr.IsEnabled(), "Auto-start enabled");
        AssertTrue(mgr.IsMinimizedConfigured(), "Minimized flag must be detected");
        AssertEqual("\"D:\\AndroidRemote\\AndroidRemote.Receiver.exe\" --minimized", store.Values[WindowsStartupManager.DefaultValueName], "Command must include --minimized");
        AssertEqual(1, store.Values.Count, "Single registry value prevents duplicate entries");
        return Task.CompletedTask;
    }

    private static Task TestD511_S3_LaunchArgumentParserAsync()
    {
        var (p1, m1) = WindowsStartupManager.ParseLaunchArguments(Array.Empty<string>(), 45678);
        AssertEqual(45678, p1, "Default port");
        AssertTrue(!m1, "Default visible window");

        var (p2, m2) = WindowsStartupManager.ParseLaunchArguments(new[] { "--minimized" }, 45678);
        AssertEqual(45678, p2, "Default port with --minimized");
        AssertTrue(m2, "Minimized flag parsed");

        var (p3, m3) = WindowsStartupManager.ParseLaunchArguments(new[] { "45690", "--minimized" }, 45678);
        AssertEqual(45690, p3, "Custom port parsed");
        AssertTrue(m3, "Minimized flag parsed alongside custom port");
        return Task.CompletedTask;
    }

    private static async Task TestD512_M1_CtrlMultiClickFifoOverTlsAsync()
    {
        await using var h = new IsolatedServerHarness(enableInputInjection: true);
        using var dev = new TestDeviceIdentity("CtrlClickPhone");
        var paired = await RunPairingFlowAsync(h.Port, dev, h.PairingManager.StartNewPairingSession().ActiveCode!, h.PairingManager);
        var auth = await AuthenticateAsync(h.Port, dev, paired.ServerSpki, keepOpen: true);
        AssertTrue(auth.Ok && auth.Conn is not null, "Auth must succeed");

        using (auth.Conn!)
        {
            await auth.Conn!.SendLineAsync("MOD|1");
            await auth.Conn!.SendLineAsync("BTN|L|C");
            await auth.Conn!.SendLineAsync("BTN|L|C");
            await auth.Conn!.SendLineAsync("MOD|0");
            await auth.Conn!.SendLineAsync("PING|ctrl-clicks");
            AssertEqual("PONG|ctrl-clicks", await auth.Conn!.ReadLineAsync(), "Commands flushed");

            var ctrlSteps = h.Injector.KeyEvents.SelectMany(e => e.Steps).Where(s => s.VirtualKey == 0x11).ToList();
            AssertEqual(2, ctrlSteps.Count, "Exactly 1 CTRL DOWN and 1 CTRL UP");
            AssertTrue(!ctrlSteps[0].KeyUp, "First Ctrl step must be DOWN");
            AssertTrue(ctrlSteps[1].KeyUp, "Second Ctrl step must be UP");
        }
    }

    private static async Task TestD512_M2_ShiftAndCtrlShiftIndependentReleaseAsync()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(1);

        // Shift down -> click -> Shift up
        AssertTrue(coord.SetHeldModifiers(1, 4, out _), "Shift DOWN");
        AssertEqual(4, coord.SubmittedHeldModifierMask, "Shift held");
        AssertTrue(coord.ClickMouseButton(1, MouseButton.Left, out _), "Shift + Click");
        AssertEqual(4, coord.SubmittedHeldModifierMask, "Mouse click must not clear Shift");
        AssertTrue(coord.SetHeldModifiers(1, 0, out _), "Shift UP");
        AssertEqual(0, coord.SubmittedHeldModifierMask, "Shift released");

        // Ctrl + Shift down -> release Shift only -> Ctrl remains held -> release Ctrl
        AssertTrue(coord.SetHeldModifiers(1, 1 | 4, out _), "Ctrl+Shift DOWN");
        AssertEqual(5, coord.SubmittedHeldModifierMask, "Both held");
        AssertTrue(coord.SetHeldModifiers(1, 1, out _), "Release Shift only");
        AssertEqual(1, coord.SubmittedHeldModifierMask, "Ctrl still held");
        AssertTrue(coord.SetHeldModifiers(1, 0, out _), "Release Ctrl");
        AssertEqual(0, coord.SubmittedHeldModifierMask, "All released");
        await Task.CompletedTask;
    }

    private static Task TestD512_M3_ShortcutsWithHeldModifiersAsync()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(1);

        AssertTrue(coord.SetHeldModifiers(1, 1, out _), "Hold Ctrl");
        inj.KeyEvents.Clear();

        foreach (string k in new[] { "A", "C", "V", "X" })
        {
            AssertTrue(coord.SendVirtualKeyWithHeldAwareness(1, k, 1, out _), $"Ctrl+{k}");
        }

        var allSteps = inj.KeyEvents.SelectMany(e => e.Steps).ToList();
        // Because Ctrl was already held, none of the 4 shortcuts should emit extra VK_CONTROL DOWN or UP!
        AssertEqual(0, allSteps.Count(s => s.VirtualKey == 0x11), "No duplicate Ctrl DOWN/UP while held");
        AssertEqual(8, allSteps.Count, "4 keys x (DOWN+UP) = 8 steps");
        AssertEqual(1, coord.SubmittedHeldModifierMask, "Ctrl still held until explicit release");

        AssertTrue(coord.SetHeldModifiers(1, 0, out _), "Release Ctrl");
        var afterRelease = inj.KeyEvents.SelectMany(e => e.Steps).ToList();
        AssertEqual(1, afterRelease.Count(s => s.VirtualKey == 0x11 && s.KeyUp), "Single Ctrl UP emitted");
        return Task.CompletedTask;
    }

    private static Task TestD512_M4_ModifierHeldDuringMouseLockAsync()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(1);

        AssertTrue(coord.SetHeldModifiers(1, 4, out _), "Hold Shift");
        AssertTrue(coord.PressMouseButton(1, MouseButton.Left, out _), "Mouse lock DOWN");
        coord.MoveCursorRelative(1, 20, 10);
        AssertEqual(4, coord.SubmittedHeldModifierMask, "Shift remains held during drag");
        AssertTrue(coord.ReleaseMouseButton(1, MouseButton.Left, out _), "Mouse lock UP");
        AssertEqual(4, coord.SubmittedHeldModifierMask, "Shift remains held after drag until user releases");
        AssertTrue(coord.SetHeldModifiers(1, 0, out _), "Release Shift");
        AssertEqual(0, coord.SubmittedHeldModifierMask, "Shift released");
        return Task.CompletedTask;
    }

    private static Task TestD512_M5_DisconnectReleasesHeldModifiersAsync()
    {
        var inj = new SimulatedInputInjector();
        using var coord = new InputRecoveryCoordinator(inj);
        coord.BeginSession(42);

        AssertTrue(coord.SetHeldModifiers(42, 1 | 4, out _), "Hold Ctrl + Shift");
        inj.KeyEvents.Clear();

        int released = coord.EndSession(42);
        AssertEqual(2, released, "EndSession must release both Ctrl and Shift");
        AssertEqual(0, coord.SubmittedHeldModifierMask, "Held modifier mask must be 0 after disconnect");
        var steps = inj.KeyEvents.SelectMany(e => e.Steps).ToList();
        AssertTrue(steps.Any(s => s.VirtualKey == 0x11 && s.KeyUp), "VK_CONTROL UP emitted on disconnect");
        AssertTrue(steps.Any(s => s.VirtualKey == 0x10 && s.KeyUp), "VK_SHIFT UP emitted on disconnect");
        return Task.CompletedTask;
    }

    private static Task TestD5122_U1_DesktopClassifierAsync()
    {
        AssertEqual(WindowsDesktopKind.Default, WindowsDesktopContextHelper.ClassifyDesktopName("Default"), "Default desktop");
        AssertEqual(WindowsDesktopKind.WinlogonSecureDesktop, WindowsDesktopContextHelper.ClassifyDesktopName("Winlogon"), "Winlogon UAC secure desktop");
        AssertEqual(WindowsDesktopKind.WinlogonSecureDesktop, WindowsDesktopContextHelper.ClassifyDesktopName("SecureDesktop"), "SecureDesktop alias");
        AssertEqual(WindowsDesktopKind.ScreenSaver, WindowsDesktopContextHelper.ClassifyDesktopName("Screen-saver"), "Screen-saver desktop");
        AssertEqual(WindowsDesktopKind.Unknown, WindowsDesktopContextHelper.ClassifyDesktopName(""), "Empty desktop");
        return Task.CompletedTask;
    }

    private static Task TestD5122_U2_CapabilityEvaluatorAsync()
    {
        // Standard user on Default desktop -> StandardControl, no elevated, no secure desktop
        var std = WindowsDesktopContextHelper.EvaluateCapability(false, false, false, false, "Default");
        AssertEqual(AdvancedControlCapabilityState.StandardControl, std.CapabilityState, "Standard user state");
        AssertTrue(!std.CanControlElevatedApps && !std.CanControlSecureDesktop, "Standard user cannot control elevated or UAC");

        // Running as Administrator on Default -> ElevatedAppsAvailable, STILL cannot control UAC Secure Desktop!
        var admin = WindowsDesktopContextHelper.EvaluateCapability(true, false, false, false, "Default");
        AssertEqual(AdvancedControlCapabilityState.ElevatedAppsAvailable, admin.CapabilityState, "Admin state on Default");
        AssertTrue(admin.CanControlElevatedApps, "Admin can control elevated apps on Default");
        AssertTrue(!admin.CanControlSecureDesktop, "Ordinary Admin MUST NOT claim UAC Secure Desktop support");

        // Admin when UAC Winlogon is active -> SecureDesktopUnavailable
        var adminUac = WindowsDesktopContextHelper.EvaluateCapability(true, false, false, false, "Winlogon");
        AssertEqual(AdvancedControlCapabilityState.SecureDesktopUnavailable, adminUac.CapabilityState, "Admin on Winlogon reports unavailable");

        // Installed SYSTEM service -> SecureDesktopSupported
        var sysSvc = WindowsDesktopContextHelper.EvaluateCapability(false, true, false, true, "Winlogon");
        AssertEqual(AdvancedControlCapabilityState.SecureDesktopSupported, sysSvc.CapabilityState, "SYSTEM service supports Secure Desktop");
        AssertTrue(sysSvc.CanControlElevatedApps && sysSvc.CanControlSecureDesktop, "SYSTEM service supports both");
        return Task.CompletedTask;
    }

    private static Task TestD5122_U3_LiveCapabilityQueryAsync()
    {
        var live = WindowsDesktopContextHelper.QueryCurrentProcessCapability(isServiceInstalledAndAuthorized: false);
        AssertTrue(!live.CanControlSecureDesktop, "Standard test runner must not claim Secure Desktop capability");
        return Task.CompletedTask;
    }

    private static Task TestD5122_U4_BrokerValidatorFailClosedAsync()
    {
        var res = AndroidRemote.InputCore.Ipc.BrokerInstallationValidator.ValidateExecutableDeployment(
            @"D:\Downloads\AndroidRemote\Pruebas\Windows\AndroidRemote.Receiver.exe",
            AndroidRemote.InputCore.Ipc.BrokerInstallationValidator.DefaultProtectedInstallRoot,
            requireAclCheck: false);
        AssertTrue(!res.IsValid, "Portable/staging path must be rejected fail-closed");
        AssertEqual("UNTRUSTED_DIRECTORY", res.ReasonCode, "Reason code must be UNTRUSTED_DIRECTORY");
        return Task.CompletedTask;
    }

    private static Task TestD5123_S1_BrokerModifierProtocolAsync()
    {
        AssertTrue(AndroidRemote.InputCore.Ipc.BrokerIpcProtocol.TryParseCommand("MOD|1|42|5", out var cmd, out _), "Valid MOD command must parse");
        AssertEqual(AndroidRemote.InputCore.Ipc.BrokerCommandKind.SetHeldModifiers, cmd.Kind, "Command kind must be SetHeldModifiers");
        AssertEqual(5, cmd.ModifierMask, "Modifier mask 5 (Ctrl+Shift)");
        AssertTrue(AndroidRemote.InputCore.Ipc.BrokerIpcProtocol.IsEssentialCleanupCommand(cmd.Kind, cmd.ButtonOp), "MOD must bypass rate limit to prevent stuck keys");

        AssertTrue(!AndroidRemote.InputCore.Ipc.BrokerIpcProtocol.TryParseCommand("MOD|2|42|99", out _, out var errRange), "Out-of-range mask rejected");
        AssertEqual("INVALID_MODIFIER", errRange, "Range error code");

        AssertTrue(!AndroidRemote.InputCore.Ipc.BrokerIpcProtocol.TryParseCommand("EXEC|3|42|cmd.exe", out _, out var errExec), "Arbitrary EXEC command must be rejected");
        AssertEqual("UNKNOWN_COMMAND", errExec, "Unknown command rejected fail-closed");
        return Task.CompletedTask;
    }

    private static Task TestD5123_S2_DesktopSwitchingInjectorAsync()
    {
        var sim = new SimulatedInputInjector();
        using var switching = new DesktopSwitchingInputInjector(sim);
        var moveRes = switching.MoveCursorRelative(10, -5);
        AssertTrue(moveRes.FullSuccess, "Move through windowless desktop-switching worker must succeed");
        AssertEqual(1, sim.MoveCount, "Inner injector received exactly 1 move");

        var keyRes = switching.SendKeySteps(new[] { new KeyStrokeStep(0x11, KeyUp: false, Extended: false) });
        AssertTrue(keyRes.FullSuccess, "Key step through worker must succeed");
        AssertEqual(1, sim.KeyEvents.Count, "Inner injector received key step");
        return Task.CompletedTask;
    }

    private static Task TestD5123_S3_ServiceStatusReadOnlyAsync()
    {
        var snap = AndroidRemote.InputCore.Ipc.WindowsInputServiceStatus.QueryStatus();
        AssertTrue(!snap.IsInstalled || snap.RawServiceState >= 0, "Read-only SCM query must execute without throwing under standard user");
        return Task.CompletedTask;
    }

    // ==================== PHASE D.5.2.3 STAGE A TESTS ====================

    private static Task TestD523A_1_StatusParserAsync()
    {
        AssertTrue(
            AndroidRemote.InputCore.Input.Esp32ProtocolParser.TryParseStatusLine(
                "STATUS|fw=D5.2.1|mounted=1|mod=0x00|keys=0|btns=0x00",
                out var ready,
                out _),
            "Valid neutral STATUS line must parse");
        AssertTrue(ready is not null, "Parsed snapshot must be non-null");
        AssertEqual("D5.2.1", ready!.FirmwareVersion, "Firmware version");
        AssertTrue(ready.IsMounted, "mounted=1");
        AssertTrue(ready.IsNeutralHidState, "mod=0, keys=0, btns=0 -> neutral");
        AssertTrue(ready.IsReadyForHostInput, "mounted + neutral -> ready");

        AssertTrue(
            AndroidRemote.InputCore.Input.Esp32ProtocolParser.TryParseStatusLine(
                "STATUS|fw=D5.2.1|mounted=1|mod=0x01|keys=2|btns=0x01",
                out var held,
                out _),
            "Non-neutral STATUS line must parse");
        AssertTrue(!held!.IsNeutralHidState, "Held mod/keys/btns must not be neutral");
        AssertTrue(!held.IsReadyForHostInput, "Non-neutral must not be ready");

        AssertTrue(
            AndroidRemote.InputCore.Input.Esp32ProtocolParser.TryParseStatusLine(
                "STATUS|fw=D5.2.1|mounted=0|mod=0x00|keys=0|btns=0x00",
                out var unmounted,
                out _),
            "Unmounted STATUS line must parse");
        AssertTrue(!unmounted!.IsMounted, "mounted=0");
        AssertTrue(unmounted.IsNeutralHidState, "Unmounted with 0/0/0 is still neutral");
        AssertTrue(!unmounted.IsReadyForHostInput, "Unmounted must not be ready");

        AssertTrue(!AndroidRemote.InputCore.Input.Esp32ProtocolParser.TryParseStatusLine("", out _, out _), "Empty rejected");
        AssertTrue(!AndroidRemote.InputCore.Input.Esp32ProtocolParser.TryParseStatusLine("PONG", out _, out _), "PONG is not STATUS");
        AssertTrue(!AndroidRemote.InputCore.Input.Esp32ProtocolParser.TryParseStatusLine("STATUS|fw=D5.2.1|mounted=2|mod=0x00|keys=0|btns=0x00", out _, out _), "Invalid mounted rejected");
        AssertTrue(!AndroidRemote.InputCore.Input.Esp32ProtocolParser.TryParseStatusLine("STATUS|fw=D5.2.1|mounted=1|mod=0xZZ|keys=0|btns=0x00", out _, out _), "Invalid hex rejected");
        AssertTrue(!AndroidRemote.InputCore.Input.Esp32ProtocolParser.TryParseStatusLine("STATUS|fw=D5.2.1|mounted=1|mod=0x00|keys=9|btns=0x00", out _, out _), "Keys > 6 rejected");
        return Task.CompletedTask;
    }

    private static async Task TestD523A_2_MultiCandidateDiscoveryAsync()
    {
        var candidates = new[]
        {
            new AndroidRemote.InputCore.Input.Esp32SerialPortCandidate("COM4", "VID_1A86&PID_55D3", "INST1", "USB-Enhanced-SERIAL CH343 (COM4)", true),
            new AndroidRemote.InputCore.Input.Esp32SerialPortCandidate("COM7", "VID_1A86&PID_55D3", "INST2", "USB-Enhanced-SERIAL CH343 (COM7)", true),
            new AndroidRemote.InputCore.Input.Esp32SerialPortCandidate("COM9", "VID_1A86&PID_55D3", "INST3", "USB-Enhanced-SERIAL CH343 (COM9)", true),
        };

        var ch7 = new SimulatedEsp32SerialChannel("COM7", new[] { "RANDOM_DEVICE_OK" });
        var ch9 = new SimulatedEsp32SerialChannel("COM9", new[]
        {
            "I (522) main: TinyUSB composite HID ready",
            "PONG",
            "STATUS|fw=D5.2.1|mounted=1|mod=0x00|keys=0|btns=0x00"
        });

        var factory = new SimulatedEsp32SerialChannelFactory(port => port switch
        {
            "COM4" => throw new IOException("Access is denied (port busy)"),
            "COM7" => ch7,
            "COM9" => ch9,
            _ => throw new InvalidOperationException($"Unexpected port {port}")
        });

        using var client = new AndroidRemote.InputCore.Input.Esp32DiagnosticClient(
            new StaticEsp32PortEnumerator(candidates),
            factory,
            new AndroidRemote.InputCore.Input.Esp32DiagnosticOptions
            {
                PerPortTimeout = TimeSpan.FromMilliseconds(500),
                IoStepTimeout = TimeSpan.FromMilliseconds(150)
            });

        var report = await client.DiscoverAndProbeAsync();
        AssertTrue(report.FoundVerifiedDevice, "Verified ESP32-S3 on COM9 must be found");
        AssertTrue(report.SelectedDevice is not null, "SelectedDevice must be populated");
        AssertEqual("COM9", report.SelectedDevice!.PortName, "Must select COM9 without hardcoding COM5");
        AssertEqual(AndroidRemote.InputCore.Input.Esp32ProbeOutcome.VerifiedReady, report.SelectedDevice.Outcome, "Outcome must be VerifiedReady");
        AssertEqual(3, report.ProbeAttempts.Count, "All 3 candidates probed in order until COM9 succeeded");
        AssertEqual(AndroidRemote.InputCore.Input.Esp32ProbeOutcome.OpenFailed, report.ProbeAttempts[0].Outcome, "COM4 busy -> OpenFailed");
        AssertEqual(AndroidRemote.InputCore.Input.Esp32ProbeOutcome.PingFailed, report.ProbeAttempts[1].Outcome, "COM7 wrong device -> PingFailed");
        AssertTrue(ch7.Disposed, "COM7 channel must be disposed");
        AssertTrue(ch9.Disposed, "COM9 channel must be disposed");
    }

    private static async Task TestD523A_3_NotReadyDetectionAsync()
    {
        var candidates = new[]
        {
            new AndroidRemote.InputCore.Input.Esp32SerialPortCandidate("COM8", "VID_1A86&PID_55D3", "INST8", "CH343 (COM8)", true)
        };

        var ch8 = new SimulatedEsp32SerialChannel("COM8", new[]
        {
            "PONG",
            "STATUS|fw=D5.2.1|mounted=0|mod=0x02|keys=0|btns=0x00"
        });

        using var client = new AndroidRemote.InputCore.Input.Esp32DiagnosticClient(
            new StaticEsp32PortEnumerator(candidates),
            new SimulatedEsp32SerialChannelFactory(_ => ch8));

        var report = await client.DiscoverAndProbeAsync();
        AssertTrue(report.FoundVerifiedDevice, "Device responded to PING and STATUS");
        AssertEqual(AndroidRemote.InputCore.Input.Esp32ProbeOutcome.VerifiedNotReady, report.SelectedDevice!.Outcome, "mounted=0 must be VerifiedNotReady");
        AssertTrue(!report.SelectedDevice.Status!.IsMounted, "IsMounted must be false");
        AssertTrue(!report.SelectedDevice.Status.IsNeutralHidState, "mod=0x02 must not be neutral");
        AssertTrue(ch8.Disposed, "COM8 channel must be disposed");
    }

    private static async Task TestD523A_4_NoCandidatesAndTimeoutsAsync()
    {
        using var emptyClient = new AndroidRemote.InputCore.Input.Esp32DiagnosticClient(
            new StaticEsp32PortEnumerator(Array.Empty<AndroidRemote.InputCore.Input.Esp32SerialPortCandidate>()),
            new SimulatedEsp32SerialChannelFactory(_ => throw new InvalidOperationException("Must not open any port")));

        var emptyReport = await emptyClient.DiscoverAndProbeAsync();
        AssertTrue(!emptyReport.FoundVerifiedDevice, "Empty discovery must not find device");
        AssertEqual(0, emptyReport.ProbeAttempts.Count, "Zero probes when zero candidates");

        var silentChannel = new SimulatedEsp32SerialChannel("COM6", Array.Empty<string>());
        using var timeoutClient = new AndroidRemote.InputCore.Input.Esp32DiagnosticClient(
            new StaticEsp32PortEnumerator(new[]
            {
                new AndroidRemote.InputCore.Input.Esp32SerialPortCandidate("COM6", "VID_1A86&PID_55D3", "INST6", "CH343 (COM6)", true)
            }),
            new SimulatedEsp32SerialChannelFactory(_ => silentChannel),
            new AndroidRemote.InputCore.Input.Esp32DiagnosticOptions
            {
                PerPortTimeout = TimeSpan.FromMilliseconds(300),
                IoStepTimeout = TimeSpan.FromMilliseconds(50)
            });

        var timeoutReport = await timeoutClient.DiscoverAndProbeAsync();
        AssertTrue(!timeoutReport.FoundVerifiedDevice, "Silent port must fail cleanly");
        AssertEqual(AndroidRemote.InputCore.Input.Esp32ProbeOutcome.PingFailed, timeoutReport.ProbeAttempts[0].Outcome, "Silent port -> PingFailed");
        AssertTrue(silentChannel.Disposed, "Silent channel must be disposed");
    }

    private static async Task TestD523A_5_CancellationAndDisposeAsync()
    {
        var blockingChannel = new SimulatedEsp32SerialChannel("COM11", Array.Empty<string>(), delayPerRead: TimeSpan.FromSeconds(5));
        using var client = new AndroidRemote.InputCore.Input.Esp32DiagnosticClient(
            new StaticEsp32PortEnumerator(Array.Empty<AndroidRemote.InputCore.Input.Esp32SerialPortCandidate>()),
            new SimulatedEsp32SerialChannelFactory(_ => blockingChannel),
            new AndroidRemote.InputCore.Input.Esp32DiagnosticOptions
            {
                PerPortTimeout = TimeSpan.FromSeconds(5),
                IoStepTimeout = TimeSpan.FromSeconds(5)
            });

        using var cts = new CancellationTokenSource(TimeSpan.FromMilliseconds(80));
        var result = await client.ProbePortAsync("COM11", cts.Token);
        AssertEqual(AndroidRemote.InputCore.Input.Esp32ProbeOutcome.Cancelled, result.Outcome, "Caller cancellation must return Cancelled");
        AssertTrue(blockingChannel.Disposed, "Channel must be disposed immediately on cancellation");
    }

    private static async Task TestD523A_6_ReadOnlyCommandsAndComOrderingAsync()
    {
        var ch = new SimulatedEsp32SerialChannel("COM12", new[]
        {
            "PONG",
            "STATUS|fw=D5.2.1|mounted=1|mod=0x00|keys=0|btns=0x00"
        });

        using var client = new AndroidRemote.InputCore.Input.Esp32DiagnosticClient(
            new StaticEsp32PortEnumerator(Array.Empty<AndroidRemote.InputCore.Input.Esp32SerialPortCandidate>()),
            new SimulatedEsp32SerialChannelFactory(_ => ch));

        var res = await client.ProbePortAsync("COM12");
        AssertEqual(AndroidRemote.InputCore.Input.Esp32ProbeOutcome.VerifiedReady, res.Outcome, "Probe must succeed");
        AssertEqual(2, ch.SentLines.Count, "Stage A must send exactly 2 commands (PING and STATUS)");
        AssertEqual("PING", ch.SentLines[0], "First command must be PING");
        AssertEqual("STATUS", ch.SentLines[1], "Second command must be STATUS");

        AssertTrue(AndroidRemote.InputCore.Input.WindowsCh343SerialPortEnumerator.CompareComPortNames("COM3", "COM10") < 0, "COM3 must sort before COM10");
        AssertTrue(AndroidRemote.InputCore.Input.WindowsCh343SerialPortEnumerator.CompareComPortNames("COM5", "COM5") == 0, "COM5 == COM5");
    }

    private sealed class StaticEsp32PortEnumerator : AndroidRemote.InputCore.Input.IEsp32SerialPortEnumerator
    {
        private readonly IReadOnlyList<AndroidRemote.InputCore.Input.Esp32SerialPortCandidate> _candidates;
        public StaticEsp32PortEnumerator(IReadOnlyList<AndroidRemote.InputCore.Input.Esp32SerialPortCandidate> candidates) => _candidates = candidates;
        public IReadOnlyList<AndroidRemote.InputCore.Input.Esp32SerialPortCandidate> EnumerateActiveCandidates() => _candidates;
    }

    private sealed class SimulatedEsp32SerialChannelFactory : AndroidRemote.InputCore.Input.IEsp32SerialChannelFactory
    {
        private readonly Func<string, AndroidRemote.InputCore.Input.IEsp32SerialChannel> _opener;
        public SimulatedEsp32SerialChannelFactory(Func<string, AndroidRemote.InputCore.Input.IEsp32SerialChannel> opener) => _opener = opener;
        public AndroidRemote.InputCore.Input.IEsp32SerialChannel OpenExclusive(string portName, int baudRate, TimeSpan ioTimeout) => _opener(portName);
    }

    private sealed class SimulatedEsp32SerialChannel : AndroidRemote.InputCore.Input.IEsp32SerialChannel
    {
        private readonly Queue<string> _rxLines;
        private readonly TimeSpan _delayPerRead;
        public List<string> SentLines { get; } = new();
        public bool Disposed { get; private set; }
        public string PortName { get; }

        public SimulatedEsp32SerialChannel(string portName, IEnumerable<string> rxLines, TimeSpan delayPerRead = default)
        {
            PortName = portName;
            _rxLines = new Queue<string>(rxLines);
            _delayPerRead = delayPerRead;
        }

        public Task WriteLineAsync(string line, CancellationToken cancellationToken)
        {
            cancellationToken.ThrowIfCancellationRequested();
            SentLines.Add(line);
            return Task.CompletedTask;
        }

        public async Task<string?> ReadLineAsync(TimeSpan timeout, CancellationToken cancellationToken)
        {
            if (_delayPerRead > TimeSpan.Zero)
                await Task.Delay(_delayPerRead, cancellationToken);

            cancellationToken.ThrowIfCancellationRequested();
            return _rxLines.Count > 0 ? _rxLines.Dequeue() : null;
        }

        public void Dispose() => Disposed = true;
    }

    // ==================== PHASE D.5.2.3 STAGE B TESTS ====================

    private static Task TestD523B_1_FragmentationAndConservationAsync()
    {
        var packets = AndroidRemote.InputCore.Input.Esp32MouseMoveCoalescer.FragmentDelta(300, -260);
        AssertEqual(3, packets.Count, "300,-260 should fragment into 3 packets");

        int sumX = 0, sumY = 0;
        foreach (var (dx, dy) in packets)
        {
            AssertTrue(dx >= -127 && dx <= 127, $"dx out of range: {dx}");
            AssertTrue(dy >= -127 && dy <= 127, $"dy out of range: {dy}");
            sumX += dx;
            sumY += dy;
        }
        AssertEqual(300, sumX, "Exact X displacement conservation");
        AssertEqual(-260, sumY, "Exact Y displacement conservation");

        var negPackets = AndroidRemote.InputCore.Input.Esp32MouseMoveCoalescer.FragmentDelta(-500, 128);
        int negSumX = 0, negSumY = 0;
        foreach (var (dx, dy) in negPackets)
        {
            AssertTrue(dx >= -127 && dx <= 127, "neg dx in range");
            AssertTrue(dy >= -127 && dy <= 127, "neg dy in range");
            negSumX += dx;
            negSumY += dy;
        }
        AssertEqual(-500, negSumX, "Exact negative X conservation");
        AssertEqual(128, negSumY, "Exact positive Y conservation");
        AssertEqual(0, AndroidRemote.InputCore.Input.Esp32MouseMoveCoalescer.FragmentDelta(0, 0).Count, "Zero delta emits 0 packets");
        return Task.CompletedTask;
    }

    private static Task TestD523B_2_FractionalAccumulationAsync()
    {
        var coalescer = new AndroidRemote.InputCore.Input.Esp32MouseMoveCoalescer();

        // Positive sub-pixel accumulation: 0.4 * 3 = 1.2 -> emits 1, retains 0.2
        AssertTrue(!coalescer.AddDelta(0.4, -0.4), "0.4,-0.4 has no integer step yet");
        AssertTrue(!coalescer.AddDelta(0.4, -0.4), "0.8,-0.8 has no integer step yet");
        AssertTrue(coalescer.AddDelta(0.4, -0.4), "1.2,-1.2 crosses integer threshold");

        AssertTrue(coalescer.TryDequeuePacket(out sbyte sx1, out sbyte sy1), "Must dequeue (1, -1)");
        AssertEqual((sbyte)1, sx1, "Emitted X=1");
        AssertEqual((sbyte)-1, sy1, "Emitted Y=-1");
        AssertTrue(!coalescer.TryDequeuePacket(out _, out _), "Remainder (0.2, -0.2) must not dequeue yet");

        // Add 0.85, -0.85 -> 1.05, -1.05 -> emits another (1, -1)
        AssertTrue(coalescer.AddDelta(0.85, -0.85), "Remainder + 0.85 crosses 1.0");
        AssertTrue(coalescer.TryDequeuePacket(out sbyte sx2, out sbyte sy2), "Must dequeue second (1, -1)");
        AssertEqual((sbyte)1, sx2, "Second X=1");
        AssertEqual((sbyte)-1, sy2, "Second Y=-1");

        // Verify NaN/Infinity safely ignored
        AssertTrue(!coalescer.AddDelta(double.NaN, 1.0), "NaN rejected");
        AssertTrue(!coalescer.AddDelta(double.PositiveInfinity, 0.0), "Infinity rejected");
        return Task.CompletedTask;
    }

    private static Task TestD523B_3_BoundedCoalescingAndResetAsync()
    {
        var coalescer = new AndroidRemote.InputCore.Input.Esp32MouseMoveCoalescer(maxPendingMagnitude: 500.0);

        for (int i = 0; i < 10_000; i++)
        {
            coalescer.AddDelta(2.0, -3.0);
        }

        AssertEqual(10_000L, coalescer.CoalescedInputCount, "All 10,000 events counted");
        var (remX, remY) = coalescer.GetPendingRemainder();
        AssertTrue(remX <= 500.0 && remX >= -500.0, $"X must be bounded at 500, got {remX}");
        AssertTrue(remY <= 500.0 && remY >= -500.0, $"Y must be bounded at -500, got {remY}");

        // Drain bounded remainder and verify max packet count is strictly bounded (ceil(500/127) = 4 packets)
        int packetCount = 0;
        while (coalescer.TryDequeuePacket(out sbyte dx, out sbyte dy))
        {
            AssertTrue(dx >= -127 && dx <= 127, "Packet X bounded");
            AssertTrue(dy >= -127 && dy <= 127, "Packet Y bounded");
            packetCount++;
        }
        AssertEqual(4, packetCount, "Bounded 500px backlog drains in exactly 4 HID packets");

        coalescer.AddDelta(99.5, -44.25);
        coalescer.Reset();
        AssertTrue(!coalescer.TryDequeuePacket(out _, out _), "Reset must clear all pending deltas");
        return Task.CompletedTask;
    }

    private static async Task TestD523B_4_ExclusiveOwnershipAndLatchedInputAsync()
    {
        var candidates = new[]
        {
            new AndroidRemote.InputCore.Input.Esp32SerialPortCandidate("COM5", "VID_1A86&PID_55D3", "INST5", "CH343 (COM5)", true)
        };

        var espChannel = new InteractiveEsp32SerialChannel("COM5", mounted: true);
        using var espBackend = new AndroidRemote.InputCore.Input.Esp32MouseMovementBackend(
            new StaticEsp32PortEnumerator(candidates),
            new SimulatedEsp32SerialChannelFactory(_ => espChannel),
            options: new AndroidRemote.InputCore.Input.Esp32MovementBackendOptions
            {
                MinPacketInterval = TimeSpan.Zero,
                CommandIoTimeout = TimeSpan.FromMilliseconds(500)
            });

        var simStandard = new SimulatedInputInjector();
        using var adapter = new AndroidRemote.InputCore.Ipc.BrokerFallbackInputAdapter(simStandard, esp32MovementRouter: espBackend);
        adapter.BeginSession(1001, "dev-esp32");

        // 1. Default is Standard (ESP32 disabled)
        AssertTrue(!espBackend.IsMovementActive, "ESP32 movement must be disabled by default");
        adapter.MoveCursorRelative(1001, 15, -10);
        AssertEqual(1, simStandard.MoveCount, "Default movement must go to Standard");

        // 2. Enable ESP32 movement -> exclusive ownership, zero duplicate to Standard
        bool enabled = await espBackend.EnableAsync();
        AssertTrue(enabled, "ESP32 movement backend must enable cleanly");
        AssertTrue(espBackend.IsMovementActive, "Backend must be Active");

        adapter.MoveCursorRelative(1001, 300, -150);
        AssertEqual(1, simStandard.MoveCount, "Standard MoveCount must NOT increment while ESP32 owns movement (zero duplicate)");

        // 3. Mouse buttons, scroll, latched modifiers & text still work on Standard seamlessly
        AssertTrue(adapter.MouseButtonOperation(1001, MouseButton.Left, AndroidRemote.InputCore.Ipc.BrokerButtonOp.Down, out _), "Left DOWN on Standard");
        AssertTrue(adapter.SetHeldModifiers(1001, 0x05, out _), "Latched Ctrl+Shift on Standard");
        AssertTrue(adapter.ScrollVertical(1001, 120).FullSuccess, "Scroll on Standard");
        AssertTrue(adapter.SendUnicodeText(1001, "ok", out _), "Unicode text on Standard");
        AssertTrue(adapter.SetHeldModifiers(1001, 0x00, out _), "Release latched modifiers on Standard");
        AssertTrue(adapter.MouseButtonOperation(1001, MouseButton.Left, AndroidRemote.InputCore.Ipc.BrokerButtonOp.Up, out _), "Left UP on Standard");

        // Wait for async ESP32 worker to flush all 3 fragmented packets (300, -150)
        await WaitUntilAsync(() => espChannel.ReceivedMoveSum == (300, -150), TimeSpan.FromSeconds(2));
        AssertEqual((300, -150), espChannel.ReceivedMoveSum, "ESP32 must receive exact fragmented sum (300, -150)");
        AssertEqual(3, espChannel.MovePackets.Count, "300,-150 fragments into 3 packets");
        AssertEqual(3L, espBackend.GetSnapshot().UartAcknowledgedPackets, "3 UART ACK packets recorded");

        // 4. Manual return to Standard -> subsequent moves go immediately to Standard without drop/duplication
        espBackend.Disable();
        AssertTrue(!espBackend.IsMovementActive, "Backend disabled");
        AssertTrue(espChannel.Disposed, "Serial channel disposed on Disable");

        adapter.MoveCursorRelative(1001, 20, 25);
        AssertEqual(2, simStandard.MoveCount, "Movement immediately returns to Standard after Disable");
    }

    private static async Task TestD523B_5_SerialFailureAndFallbackAsync()
    {
        var candidates = new[]
        {
            new AndroidRemote.InputCore.Input.Esp32SerialPortCandidate("COM5", "VID_1A86&PID_55D3", "INST5", "CH343 (COM5)", true)
        };

        var failingChannel = new InteractiveEsp32SerialChannel("COM5", mounted: true, failOnMoveNumber: 2, failWithDisconnect: true);
        using var espBackend = new AndroidRemote.InputCore.Input.Esp32MouseMovementBackend(
            new StaticEsp32PortEnumerator(candidates),
            new SimulatedEsp32SerialChannelFactory(_ => failingChannel),
            options: new AndroidRemote.InputCore.Input.Esp32MovementBackendOptions
            {
                MinPacketInterval = TimeSpan.Zero,
                CommandIoTimeout = TimeSpan.FromMilliseconds(200)
            });

        var simStandard = new SimulatedInputInjector();
        using var adapter = new AndroidRemote.InputCore.Ipc.BrokerFallbackInputAdapter(simStandard, esp32MovementRouter: espBackend);
        adapter.BeginSession(2001, "dev-fallback");

        AssertTrue(await espBackend.EnableAsync(), "Backend activates");
        // Send 200px so it produces 2 packets -> packet 1 succeeds, packet 2 triggers IOException disconnect
        adapter.MoveCursorRelative(2001, 200, 0);

        await WaitUntilAsync(
            () => espBackend.GetSnapshot().State == AndroidRemote.InputCore.Input.Esp32MovementBackendState.FallbackToStandard,
            TimeSpan.FromSeconds(2));

        var snap = espBackend.GetSnapshot();
        AssertEqual(AndroidRemote.InputCore.Input.Esp32MovementBackendState.FallbackToStandard, snap.State, "Must transition to FallbackToStandard");
        AssertTrue(!string.IsNullOrWhiteSpace(snap.LastError), "Fallback must record error detail");
        AssertTrue(failingChannel.Disposed, "Disconnected serial channel must be disposed");

        // Next movement immediately falls back to Standard without throwing
        int movesBefore = simStandard.MoveCount;
        adapter.MoveCursorRelative(2001, 12, -8);
        AssertEqual(movesBefore + 1, simStandard.MoveCount, "Movement immediately routes to Standard after fallback");

        // Also test timeout fallback (silent reply)
        var timeoutChannel = new InteractiveEsp32SerialChannel("COM5", mounted: true, failOnMoveNumber: 1, failWithTimeout: true);
        using var espTimeout = new AndroidRemote.InputCore.Input.Esp32MouseMovementBackend(
            new StaticEsp32PortEnumerator(candidates),
            new SimulatedEsp32SerialChannelFactory(_ => timeoutChannel),
            options: new AndroidRemote.InputCore.Input.Esp32MovementBackendOptions
            {
                MinPacketInterval = TimeSpan.Zero,
                CommandIoTimeout = TimeSpan.FromMilliseconds(50)
            });

        AssertTrue(await espTimeout.EnableAsync(), "Timeout backend activates");
        AssertTrue(espTimeout.TryEnqueueMove(10, 10), "Enqueues move");
        await WaitUntilAsync(
            () => espTimeout.GetSnapshot().State == AndroidRemote.InputCore.Input.Esp32MovementBackendState.FallbackToStandard,
            TimeSpan.FromSeconds(2));
        AssertTrue(timeoutChannel.Disposed, "Timed-out channel disposed on fallback");
    }

    private static async Task TestD523B_6_UnmountedRefusesActivationAsync()
    {
        var candidates = new[]
        {
            new AndroidRemote.InputCore.Input.Esp32SerialPortCandidate("COM5", "VID_1A86&PID_55D3", "INST5", "CH343 (COM5)", true)
        };

        var unmountedChannel = new InteractiveEsp32SerialChannel("COM5", mounted: false);
        using var espBackend = new AndroidRemote.InputCore.Input.Esp32MouseMovementBackend(
            new StaticEsp32PortEnumerator(candidates),
            new SimulatedEsp32SerialChannelFactory(_ => unmountedChannel));

        bool ok = await espBackend.EnableAsync();
        AssertTrue(!ok, "Unmounted ESP32-S3 (mounted=0) must refuse activation");
        AssertTrue(!espBackend.IsMovementActive, "Movement must remain inactive");
        AssertEqual(AndroidRemote.InputCore.Input.Esp32MovementBackendState.FallbackToStandard, espBackend.GetSnapshot().State, "State reflects refusal");
        AssertTrue(unmountedChannel.Disposed, "Channel must be closed on refusal");
    }

    private static async Task WaitUntilAsync(Func<bool> predicate, TimeSpan timeout)
    {
        var sw = Stopwatch.StartNew();
        while (!predicate() && sw.Elapsed < timeout)
        {
            await Task.Delay(10);
        }
    }

    private sealed class InteractiveEsp32SerialChannel : AndroidRemote.InputCore.Input.IEsp32SerialChannel
    {
        private readonly bool _mounted;
        private readonly int _failOnMoveNumber;
        private readonly bool _failWithDisconnect;
        private readonly bool _failWithTimeout;
        private readonly Queue<string?> _pendingReplies = new();
        private readonly object _lock = new();
        private int _moveCounter;
        private int _sumX;
        private int _sumY;

        public string PortName { get; }
        public bool Disposed { get; private set; }
        public List<(int Dx, int Dy)> MovePackets { get; } = new();
        public (int X, int Y) ReceivedMoveSum { get { lock (_lock) return (_sumX, _sumY); } }

        public InteractiveEsp32SerialChannel(
            string portName,
            bool mounted,
            int failOnMoveNumber = -1,
            bool failWithDisconnect = false,
            bool failWithTimeout = false)
        {
            PortName = portName;
            _mounted = mounted;
            _failOnMoveNumber = failOnMoveNumber;
            _failWithDisconnect = failWithDisconnect;
            _failWithTimeout = failWithTimeout;
        }

        public Task WriteLineAsync(string line, CancellationToken cancellationToken)
        {
            cancellationToken.ThrowIfCancellationRequested();
            lock (_lock)
            {
                if (line == "PING")
                {
                    _pendingReplies.Enqueue("PONG");
                }
                else if (line == "STATUS")
                {
                    _pendingReplies.Enqueue($"STATUS|fw=D5.2.1|mounted={(_mounted ? 1 : 0)}|mod=0x00|keys=0|btns=0x00");
                }
                else if (line.StartsWith("MOUSE_MOVE|", StringComparison.Ordinal))
                {
                    _moveCounter++;
                    if (_failOnMoveNumber > 0 && _moveCounter >= _failOnMoveNumber)
                    {
                        if (_failWithDisconnect)
                            throw new IOException("Simulated USB CH343 disconnect");
                        if (_failWithTimeout)
                        {
                            _pendingReplies.Enqueue(null);
                            return Task.CompletedTask;
                        }
                        _pendingReplies.Enqueue("ERR|INVALID_MOVE");
                        return Task.CompletedTask;
                    }

                    string[] parts = line.Split('|');
                    int dx = int.Parse(parts[1], System.Globalization.CultureInfo.InvariantCulture);
                    int dy = int.Parse(parts[2], System.Globalization.CultureInfo.InvariantCulture);
                    MovePackets.Add((dx, dy));
                    _sumX += dx;
                    _sumY += dy;
                    _pendingReplies.Enqueue("OK|MOUSE_MOVE");
                }
            }
            return Task.CompletedTask;
        }

        public Task<string?> ReadLineAsync(TimeSpan timeout, CancellationToken cancellationToken)
        {
            cancellationToken.ThrowIfCancellationRequested();
            lock (_lock)
            {
                return Task.FromResult(_pendingReplies.Count > 0 ? _pendingReplies.Dequeue() : null);
            }
        }

        public void Dispose() => Disposed = true;
    }
}

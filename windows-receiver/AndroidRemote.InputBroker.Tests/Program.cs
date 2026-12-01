using System.Diagnostics;
using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using AndroidRemote.InputBroker;
using AndroidRemote.InputCore.Ipc;
using AndroidRemote.Receiver.Input;

namespace AndroidRemote.InputBroker.Tests;

internal static class Program
{
    private static int _passed;
    private static int _failed;
    private static readonly string CurrentUserSid = WindowsIdentity.GetCurrent().User!.Value;
    private static readonly int CurrentWinSession = Process.GetCurrentProcess().SessionId;
    private static readonly string CurrentExePath = Path.GetFullPath(Environment.ProcessPath!);

    public static async Task<int> Main()
    {
        Console.WriteLine("=== AndroidRemote Phase D.2.2 InputBroker Isolated Test Suite ===");
        Console.WriteLine($"Mode: Non-elevated isolated Named Pipes + SimulatedInputInjector (ZERO real desktop input)");
        Console.WriteLine();

        // ===== 24 IPC SECURITY TESTS =====
        await RunAsync("SEC01 [OS+IPC]: Successful authorized test connection (real Win32 client verification + HMAC)", TestSec01_AuthorizedConnectionAsync);
        await RunAsync("SEC02 [OS+IPC]: Unauthorized client rejection (wrong ephemeral HMAC key)", TestSec02_UnauthorizedClientAsync);
        await RunAsync("SEC03 [Policy]: Incorrect Windows user SID or interactive session rejection", TestSec03_WrongUserOrSessionAsync);
        await RunAsync("SEC04 [OS+IPC]: Unexpected client process identity/executable path rejection", TestSec04_UnexpectedClientIdentityAsync);
        await RunAsync("SEC05 [Policy]: Invalid or expired authorization grant rejection", TestSec05_ExpiredAuthorizationAsync);
        await RunAsync("SEC06 [OS+IPC]: Replay of authentication material rejected (fresh single-use nonce)", TestSec06_AuthReplayRejectedAsync);
        await RunAsync("SEC07 [OS+IPC]: Replay of previous session message rejected (monotonic seq)", TestSec07_MessageReplayRejectedAsync);
        await RunAsync("SEC08 [OS]: Pipe endpoint substitution/squatting blocked by FirstPipeInstance", TestSec08_PipeSquattingBlockedAsync);
        await RunAsync("SEC09 [OS]: Second simultaneous client rejected/blocked (maxNumberOfServerInstances=1)", TestSec09_SecondSimultaneousClientAsync);
        await RunAsync("SEC10 [OS ACL]: Remote Named Pipe connections denied via NetworkSid (S-1-5-2) kernel Deny rule", TestSec10_RemotePipeDeniedInAcl);
        await RunAsync("SEC11 [OS+IPC]: Oversized message (>4096 B) rejected safely", TestSec11_OversizedMessageRejectedAsync);
        await RunAsync("SEC12 [OS+IPC]: Malformed message rejected safely", TestSec12_MalformedMessageRejectedAsync);
        await RunAsync("SEC13 [OS+IPC]: Unknown command rejected safely", TestSec13_UnknownCommandRejectedAsync);
        await RunAsync("SEC14 [OS+IPC]: Invalid numeric range and integer overflow rejected", TestSec14_InvalidNumericRangeAsync);
        await RunAsync("SEC15 [OS+IPC]: Invalid keyboard modifier mask (<0 or >15) rejected", TestSec15_InvalidModifierRejectedAsync);
        await RunAsync("SEC16 [OS+IPC]: Excessive input rate rejected with RATE_LIMIT", TestSec16_RateLimitEnforcedAsync);
        await RunAsync("SEC17 [OS+IPC]: Authentication timeout closes unresponsive client", TestSec17_AuthTimeoutAsync);
        await RunAsync("SEC18 [OS+IPC]: Client disconnection releases held synthetic input immediately", TestSec18_ClientDisconnectCleanupAsync);
        await RunAsync("SEC19 [OS+IPC]: Authorization revocation immediately blocks subsequent commands", TestSec19_AuthorizationRevocationAsync);
        await RunAsync("SEC20 [OS+IPC]: Broker shutdown releases tracked synthetic input cleanly", TestSec20_BrokerShutdownCleanupAsync);
        await RunAsync("SEC21 [OS FS]: Unsafe deployment path (Downloads/Temp/staging/writable ACL) rejected", TestSec21_UnsafeDeploymentPathRejected);
        await RunAsync("SEC22 [OS]: Production mode rejects test-only command-line flags and unsafe executable path", TestSec22_ProductionRejectsTestFlags);
        await RunAsync("SEC23 [OS+IPC]: Stale session input rejected with STALE_SESSION", TestSec23_StaleSessionRejectedAsync);
        await RunAsync("SEC24 [OS+IPC]: Unauthorized attempts to invoke non-input commands (EXEC/SHELL/POWERSHELL/REG/FILE) rejected", TestSec24_NonInputCommandsRejectedAsync);

        // ===== 20 INPUT & FALLBACK TESTS =====
        await RunAsync("INP01: Normal relative mouse movement via IPC", TestInp01_MoveAsync);
        await RunAsync("INP02: Normal vertical scrolling via IPC", TestInp02_ScrollAsync);
        await RunAsync("INP03: Mouse button DOWN and UP via IPC", TestInp03_MouseDownUpAsync);
        await RunAsync("INP04: Mouse button click via IPC", TestInp04_MouseClickAsync);
        await RunAsync("INP05: Persistent drag (DOWN + moves + UP) via IPC", TestInp05_PersistentDragAsync);
        await RunAsync("INP06: Keyboard shortcuts (COPY/PASTE/Alt+Left) via IPC", TestInp06_ShortcutsAsync);
        await RunAsync("INP07: Unicode text with Spanish characters (áéíóúñ¿¡) via IPC", TestInp07_SpanishUnicodeAsync);
        await RunAsync("INP08: BACKSPACE and DELETE commands via IPC", TestInp08_BackspaceDeleteAsync);
        await RunAsync("INP09: Failed mouse DOWN via IPC (not tracked held)", TestInp09_FailedMouseDownAsync);
        await RunAsync("INP10: Failed mouse UP via IPC (pending release preserved)", TestInp10_FailedMouseUpAsync);
        await RunAsync("INP11: Partial keyboard injection via IPC triggers reverse KEYUP recovery", TestInp11_PartialKeyboardRecoveryAsync);
        await RunAsync("INP12: Deferred release recovery after unblocking via IPC", TestInp12_DeferredReleaseRecoveryAsync);
        await RunAsync("INP13: Disconnection during active drag releases button on broker", TestInp13_DisconnectDuringDragAsync);
        await RunAsync("INP14: Broker failure during click does NOT duplicate click on standard fallback", TestInp14_BrokerFailureDuringClickNoDuplicate);
        await RunAsync("INP15: Ambiguous command completion transitions safely without replaying", TestInp15_AmbiguousTimeoutNoReplay);
        await RunAsync("INP16: Prevention of duplicate keyboard/text input after fallback", TestInp16_NoDuplicateTextAfterFallback);
        await RunAsync("INP17: Backend transition with held buttons releases cleanly before switching", TestInp17_BackendTransitionHeldButtons);
        await RunAsync("INP18: Backend transition blocked when standard pending modifier releases unresolved", TestInp18_BackendTransitionPendingModifiers);
        await RunAsync("INP19: Session revocation during active input stops broker injection immediately", TestInp19_SessionRevocationDuringInputAsync);
        await RunAsync("INP20: High-frequency movement & simultaneous scroll IPC performance benchmark", TestInp20_PerformanceBenchmarkAsync);

        Console.WriteLine();
        Console.WriteLine($"=== SUMMARY: PASSED={_passed}, FAILED={_failed}, TOTAL={_passed + _failed} ===");
        return _failed == 0 ? 0 : 1;
    }

    private static async Task RunAsync(string name, Func<Task> fn)
    {
        try
        {
            await fn();
            _passed++;
            Console.WriteLine($"[PASS] {name}");
        }
        catch (Exception ex)
        {
            _failed++;
            Console.WriteLine($"[FAIL] {name} -> {ex.Message}");
        }
    }

    private static Task RunAsync(string name, Action fn) =>
        RunAsync(name, () => { fn(); return Task.CompletedTask; });

    private static void Assert(bool cond, string msg) { if (!cond) throw new InvalidOperationException(msg); }
    private static void AssertEq<T>(T exp, T act, string msg)
    {
        if (!EqualityComparer<T>.Default.Equals(exp, act))
            throw new InvalidOperationException($"{msg} (expected={exp}, actual={act})");
    }

    // ==================== TEST SIMULATORS & HARNESS ====================

    private sealed class SimulatedInjector : IInputInjector
    {
        private readonly object _l = new();
        public bool FailAll { get; set; }
        public bool FailDown { get; set; }
        public bool FailUp { get; set; }
        public Func<KeyStrokeStep[], InputInjectionResult>? KeyHandler { get; set; }
        public int Moves { get; private set; }
        public int Scrolls { get; private set; }
        public int TotalDx { get; private set; }
        public int TotalDy { get; private set; }
        public int TotalScroll { get; private set; }
        public List<(MouseButton Btn, bool Down, bool Ok)> Buttons { get; } = new();
        public List<string> UnicodeTexts { get; } = new();
        public List<(KeyStrokeStep[] Steps, uint Accepted)> Keys { get; } = new();

        public InputInjectionResult MoveCursorRelative(int dx, int dy)
        {
            if (FailAll) return new InputInjectionResult(0, 1, 5);
            lock (_l) { Moves++; TotalDx += dx; TotalDy += dy; }
            return new InputInjectionResult(1, 1, 0);
        }

        public InputInjectionResult ScrollVertical(int wheelDelta)
        {
            if (FailAll) return new InputInjectionResult(0, 1, 5);
            lock (_l) { Scrolls++; TotalScroll += wheelDelta; }
            return new InputInjectionResult(1, 1, 0);
        }

        public InputInjectionResult SetMouseButton(MouseButton button, bool down)
        {
            bool fail = FailAll || (down && FailDown) || (!down && FailUp);
            lock (_l) { Buttons.Add((button, down, !fail)); }
            return fail ? new InputInjectionResult(0, 1, 5) : new InputInjectionResult(1, 1, 0);
        }

        public InputInjectionResult SendKeySteps(ReadOnlySpan<KeyStrokeStep> steps)
        {
            var arr = steps.ToArray();
            var res = KeyHandler is not null
                ? KeyHandler(arr)
                : FailAll ? new InputInjectionResult(0, (uint)arr.Length, 5) : new InputInjectionResult((uint)arr.Length, (uint)arr.Length, 0);
            lock (_l) { Keys.Add((arr, res.AcceptedCount)); }
            return res;
        }

        public InputInjectionResult SendUnicodeText(string text)
        {
            uint exp = (uint)(text.Length * 2);
            if (FailAll) return new InputInjectionResult(0, exp, 5);
            lock (_l) { UnicodeTexts.Add(text); }
            return new InputInjectionResult(exp, exp, 0);
        }
    }

    private sealed class FakeVerifier : IPipeClientVerifier
    {
        public VerifiedPipeClientIdentity Identity { get; set; }
        public bool DefaultDesktop { get; set; } = true;
        public VerifiedPipeClientIdentity VerifyConnectedClient(NamedPipeServerStream pipeStream) => Identity;
        public bool IsInteractiveDefaultDesktop(out string desktopName)
        {
            desktopName = DefaultDesktop ? "Default" : "Winlogon";
            return DefaultDesktop;
        }
    }

    private sealed class BrokerHarness : IAsyncDisposable
    {
        public string PipeName { get; } = "AndroidRemote_TestBroker_" + Guid.NewGuid().ToString("N");
        public byte[] EphemeralKey { get; } = RandomNumberGenerator.GetBytes(32);
        public string GrantId { get; } = "grant-" + Guid.NewGuid().ToString("N")[..8];
        public BrokerAuthorizationController Authz { get; }
        public SimulatedInjector Injector { get; } = new();
        public BrokerPipeServer Server { get; }
        public List<string> Logs { get; } = new();
        private readonly CancellationTokenSource _cts = new();
        private readonly Task _task;

        public BrokerHarness(
            IPipeClientVerifier? verifier = null,
            string? expectedReceiverExe = null,
            TimeSpan? authTimeout = null,
            int maxCmdPerSec = 5000,
            Func<long>? tickProvider = null,
            long? tickFreq = null,
            TimeSpan? grantDuration = null)
        {
            Authz = new BrokerAuthorizationController(tickProvider, tickFreq);
            string receiverPath = expectedReceiverExe ?? CurrentExePath;
            Authz.IssueGrant(GrantId, CurrentUserSid, CurrentWinSession, receiverPath, EphemeralKey, grantDuration ?? TimeSpan.FromMinutes(5));

            var opts = new BrokerServerOptions(
                PipeName: PipeName,
                AuthorizedUserSid: CurrentUserSid,
                AuthorizedWindowsSessionId: CurrentWinSession,
                ExpectedBrokerExePath: CurrentExePath,
                ExpectedReceiverExePath: receiverPath,
                AuthTimeout: authTimeout ?? TimeSpan.FromSeconds(2),
                MaxCommandsPerSecond: maxCmdPerSec);

            Server = new BrokerPipeServer(
                opts,
                BrokerDeploymentMode.IsolatedTestInternal,
                Authz,
                verifier ?? new Win32PipeClientVerifier(),
                Injector,
                msg => { lock (Logs) Logs.Add(msg); });

            _task = Task.Run(() => Server.RunAsync(_cts.Token));
            var sw = Stopwatch.StartNew();
            while (!Server.IsRunning && sw.ElapsedMilliseconds < 2000) Thread.Sleep(10);
            Thread.Sleep(25);
        }

        public async Task<BrokerPipeClient> ConnectAuthorizedAsync(long sessionId = 1, string deviceId = "dev-1")
        {
            var client = new BrokerPipeClient(PipeName);
            var (ok, detail) = await client.ConnectAndAuthenticateAsync("rcvr-1", GrantId, EphemeralKey, CurrentUserSid, CurrentWinSession, TimeSpan.FromSeconds(2));
            if (!ok) { client.Dispose(); throw new InvalidOperationException("Connect failed: " + detail); }
            var b = client.BeginSession(sessionId, deviceId);
            if (b.Outcome != BrokerCallOutcome.Succeeded) { client.Dispose(); throw new InvalidOperationException("BeginSession failed: " + b.Detail); }
            return client;
        }

        public async ValueTask DisposeAsync()
        {
            _cts.Cancel();
            try { await Task.WhenAny(_task, Task.Delay(1500)); } catch { }
            Server.Dispose();
            _cts.Dispose();
        }
    }

    private sealed class FakeBrokerClient : IBrokerInputClient
    {
        public bool IsConnected { get; set; } = true;
        public BrokerCallOutcome NextOutcome { get; set; } = BrokerCallOutcome.Succeeded;
        public int Calls { get; private set; }
        public int ReleaseAllCalls { get; private set; }

        private BrokerCallResult Make()
        {
            Calls++;
            if (NextOutcome is BrokerCallOutcome.AmbiguousTimeout or BrokerCallOutcome.BrokerUnavailable)
                IsConnected = false;
            return new BrokerCallResult(NextOutcome, NextOutcome == BrokerCallOutcome.Succeeded ? 1u : 0u, 1u, NextOutcome == BrokerCallOutcome.Succeeded ? 0 : 5, NextOutcome.ToString());
        }

        public BrokerCallResult BeginSession(long id, string dev) => Make();
        public BrokerCallResult EndSession(long id) => Make();
        public BrokerCallResult ReleaseAll(long id) { ReleaseAllCalls++; return Make(); }
        public BrokerCallResult MoveCursorRelative(long id, int dx, int dy) => Make();
        public BrokerCallResult ScrollVertical(long id, int dy) => Make();
        public BrokerCallResult MouseButtonOp(long id, MouseButton b, BrokerButtonOp op) => Make();
        public BrokerCallResult SendVirtualKey(long id, string k, int m) => Make();
        public BrokerCallResult SetHeldModifiers(long id, int m) => Make();
        public BrokerCallResult SendAction(long id, string a) => Make();
        public BrokerCallResult SendUnicodeText(long id, string t) => Make();
        public void Dispose() { IsConnected = false; }
    }

    // ==================== 24 IPC SECURITY TESTS ====================

    private static async Task TestSec01_AuthorizedConnectionAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        Assert(c.IsConnected, "Client should be connected via real Win32 verifier + HMAC");
        AssertEq(BrokerCallOutcome.Succeeded, c.MoveCursorRelative(1, 5, -3).Outcome, "MOVE should succeed");
    }

    private static async Task TestSec02_UnauthorizedClientAsync()
    {
        await using var h = new BrokerHarness();
        using var c = new BrokerPipeClient(h.PipeName);
        byte[] wrongKey = RandomNumberGenerator.GetBytes(32);
        var (ok, detail) = await c.ConnectAndAuthenticateAsync("rcvr-1", h.GrantId, wrongKey, CurrentUserSid, CurrentWinSession, TimeSpan.FromSeconds(2));
        Assert(!ok && detail.Contains("INVALID_AUTH_MAC"), $"Expected INVALID_AUTH_MAC, got {detail}");
    }

    private static async Task TestSec03_WrongUserOrSessionAsync()
    {
        var fakeVer = new FakeVerifier { Identity = new VerifiedPipeClientIdentity(true, 9999, CurrentWinSession + 1, CurrentUserSid, CurrentExePath, "") };
        await using var h = new BrokerHarness(verifier: fakeVer);
        using var c = new BrokerPipeClient(h.PipeName);
        var (ok, detail) = await c.ConnectAndAuthenticateAsync("rcvr-1", h.GrantId, h.EphemeralKey, CurrentUserSid, CurrentWinSession, TimeSpan.FromSeconds(2));
        Assert(!ok && detail.Contains("USER_OR_SESSION_MISMATCH"), $"Expected USER_OR_SESSION_MISMATCH, got {detail}");
    }

    private static async Task TestSec04_UnexpectedClientIdentityAsync()
    {
        await using var h = new BrokerHarness(expectedReceiverExe: @"C:\Program Files\AndroidRemote\AndroidRemote.Receiver.exe");
        using var c = new BrokerPipeClient(h.PipeName);
        var (ok, detail) = await c.ConnectAndAuthenticateAsync("rcvr-1", h.GrantId, h.EphemeralKey, CurrentUserSid, CurrentWinSession, TimeSpan.FromSeconds(2));
        Assert(!ok && detail.Contains("CLIENT_IDENTITY_MISMATCH"), $"Expected CLIENT_IDENTITY_MISMATCH, got {detail}");
    }

    private static async Task TestSec05_ExpiredAuthorizationAsync()
    {
        long ticks = 1000;
        await using var h = new BrokerHarness(tickProvider: () => Volatile.Read(ref ticks), tickFreq: 1000, grantDuration: TimeSpan.FromSeconds(10));
        Interlocked.Add(ref ticks, 15_000);
        using var c = new BrokerPipeClient(h.PipeName);
        var (ok, detail) = await c.ConnectAndAuthenticateAsync("rcvr-1", h.GrantId, h.EphemeralKey, CurrentUserSid, CurrentWinSession, TimeSpan.FromSeconds(2));
        Assert(!ok && detail.Contains("AUTHORIZATION_EXPIRED"), $"Expected AUTHORIZATION_EXPIRED, got {detail}");
    }

    private static async Task TestSec06_AuthReplayRejectedAsync()
    {
        await using var h = new BrokerHarness();
        // Capture a valid auth transcript from connection 1, then replay exact BROKER_AUTH line on connection 2 (different nonce!)
        string capturedAuthLine;
        using (var p1 = new NamedPipeClientStream(".", h.PipeName, PipeDirection.InOut, PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly))
        {
            await p1.ConnectAsync(2000);
            using var sr = new StreamReader(p1, Encoding.UTF8, false, 1024, leaveOpen: true);
            using var sw = new StreamWriter(p1, new UTF8Encoding(false), 1024, leaveOpen: true) { AutoFlush = true, NewLine = "\n" };
            string ch1 = (await sr.ReadLineAsync())!;
            var cp = ch1.Split('|');
            byte[] tr = BrokerIpcProtocol.BuildAuthTranscript("1", cp[2], cp[3], "rcvr-1", h.GrantId, CurrentUserSid, CurrentWinSession);
            string mac = Convert.ToBase64String(BrokerIpcProtocol.ComputeHmacSha256(h.EphemeralKey, tr));
            capturedAuthLine = $"BROKER_AUTH|1|rcvr-1|{h.GrantId}|{mac}";
            await sw.WriteLineAsync(capturedAuthLine);
            string ok1 = (await sr.ReadLineAsync())!;
            Assert(ok1.StartsWith("BROKER_OK|"), "First auth should succeed");
        }
        await Task.Delay(40);
        using (var p2 = new NamedPipeClientStream(".", h.PipeName, PipeDirection.InOut, PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly))
        {
            await p2.ConnectAsync(2000);
            using var sr = new StreamReader(p2, Encoding.UTF8, false, 1024, leaveOpen: true);
            using var sw = new StreamWriter(p2, new UTF8Encoding(false), 1024, leaveOpen: true) { AutoFlush = true, NewLine = "\n" };
            _ = await sr.ReadLineAsync(); // Fresh challenge with new nonce
            await sw.WriteLineAsync(capturedAuthLine); // Replayed auth!
            string rep2 = (await sr.ReadLineAsync())!;
            Assert(rep2.Contains("INVALID_AUTH_MAC"), $"Replayed auth must fail, got {rep2}");
        }
    }

    private static async Task TestSec07_MessageReplayRejectedAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        AssertEq(BrokerCallOutcome.Succeeded, c.MoveCursorRelative(1, 2, 2).Outcome, "First MOVE (seq=2) ok");
        var replay = c.SendRawForTest("MOVE|2|1|2|2");
        AssertEq(BrokerCallOutcome.ConfirmedRejected, replay.Outcome, "Replayed seq=2 must be rejected");
        Assert(replay.Detail.Contains("REPLAY_OR_ORDER"), $"Expected REPLAY_OR_ORDER, got {replay.Detail}");
    }

    private static async Task TestSec08_PipeSquattingBlockedAsync()
    {
        await using var h = new BrokerHarness();
        bool blocked = false;
        try
        {
            using var squatter = NamedPipeServerStreamAcl.Create(
                h.PipeName, PipeDirection.InOut, 1, PipeTransmissionMode.Byte,
                PipeOptions.Asynchronous | PipeOptions.FirstPipeInstance,
                1024, 1024, BrokerPipeServer.BuildRestrictivePipeSecurity(CurrentUserSid));
        }
        catch (UnauthorizedAccessException) { blocked = true; }
        catch (IOException) { blocked = true; }
        Assert(blocked, "Second pipe server instance on same endpoint must be blocked by FirstPipeInstance");
    }

    private static async Task TestSec09_SecondSimultaneousClientAsync()
    {
        await using var h = new BrokerHarness();
        using var c1 = await h.ConnectAuthorizedAsync();
        using var c2 = new BrokerPipeClient(h.PipeName);
        var (ok2, _) = await c2.ConnectAndAuthenticateAsync("rcvr-2", h.GrantId, h.EphemeralKey, CurrentUserSid, CurrentWinSession, TimeSpan.FromMilliseconds(250));
        Assert(!ok2, "Second simultaneous client must NOT be able to connect while first client holds the single instance");
    }

    private static void TestSec10_RemotePipeDeniedInAcl()
    {
        PipeSecurity sec = BrokerPipeServer.BuildRestrictivePipeSecurity(CurrentUserSid);
        var networkSid = new SecurityIdentifier(WellKnownSidType.NetworkSid, null);
        bool hasNetworkDeny = false;
        foreach (PipeAccessRule rule in sec.GetAccessRules(true, true, typeof(SecurityIdentifier)))
        {
            if (rule.IdentityReference.Equals(networkSid) && rule.AccessControlType == AccessControlType.Deny)
                hasNetworkDeny = true;
        }
        Assert(hasNetworkDeny, "PipeSecurity must contain explicit kernel Deny rule for NetworkSid (S-1-5-2)");
    }

    private static async Task TestSec11_OversizedMessageRejectedAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        string huge = "MOVE|99|1|" + new string('1', BrokerIpcProtocol.MaxMessageBytes + 100);
        var res = c.SendRawForTest(huge);
        Assert(res.Outcome != BrokerCallOutcome.Succeeded, "Oversized message must be rejected");
    }

    private static async Task TestSec12_MalformedMessageRejectedAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        var res = c.SendRawForTest("NOT_EVEN_PIPE_FRAMED");
        AssertEq(BrokerCallOutcome.ConfirmedRejected, res.Outcome, "Malformed must be rejected");
        Assert(res.Detail.Contains("MALFORMED"), $"Got {res.Detail}");
    }

    private static async Task TestSec13_UnknownCommandRejectedAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        var res = c.SendRawForTest("LAUNCH_APP|50|1|cmd.exe");
        AssertEq(BrokerCallOutcome.ConfirmedRejected, res.Outcome, "Unknown command rejected");
        Assert(res.Detail.Contains("UNKNOWN_COMMAND"), $"Got {res.Detail}");
    }

    private static async Task TestSec14_InvalidNumericRangeAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        var r1 = c.SendRawForTest("MOVE|50|1|999999|0");
        var r2 = c.SendRawForTest("MOVE|51|1|999999999999999999999|0");
        var r3 = c.SendRawForTest("SCROLL|52|1|-99999");
        Assert(r1.Detail.Contains("RANGE_ERROR") && r2.Detail.Contains("RANGE_ERROR") && r3.Detail.Contains("RANGE_ERROR"), "Range/overflow must fail with RANGE_ERROR");
    }

    private static async Task TestSec15_InvalidModifierRejectedAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        var r1 = c.SendRawForTest("KEY|50|1|A|99");
        var r2 = c.SendRawForTest("KEY|51|1|A|-1");
        Assert(r1.Detail.Contains("INVALID_MODIFIER") && r2.Detail.Contains("INVALID_MODIFIER"), "Invalid modifier mask must be rejected");
    }

    private static async Task TestSec16_RateLimitEnforcedAsync()
    {
        await using var h = new BrokerHarness(maxCmdPerSec: 10);
        using var c = await h.ConnectAuthorizedAsync();
        bool sawRateLimit = false;
        for (int i = 0; i < 20; i++)
        {
            var res = c.MoveCursorRelative(1, 1, 0);
            if (res.Outcome == BrokerCallOutcome.ConfirmedRejected && res.Detail.Contains("RATE_LIMIT"))
            {
                sawRateLimit = true;
                break;
            }
        }
        Assert(sawRateLimit, "Excessive input rate must trigger RATE_LIMIT");
    }

    private static async Task TestSec17_AuthTimeoutAsync()
    {
        await using var h = new BrokerHarness(authTimeout: TimeSpan.FromMilliseconds(200));
        using var p = new NamedPipeClientStream(".", h.PipeName, PipeDirection.InOut, PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
        await p.ConnectAsync(2000);
        using var sr = new StreamReader(p, Encoding.UTF8, false, 1024, leaveOpen: true);
        _ = await sr.ReadLineAsync(); // Receive challenge, never reply
        await Task.Delay(350);
        string? after = await sr.ReadLineAsync();
        Assert(after is null, "Unresponsive client must be disconnected on auth timeout");
    }

    private static async Task TestSec18_ClientDisconnectCleanupAsync()
    {
        await using var h = new BrokerHarness();
        using (var c = await h.ConnectAuthorizedAsync())
        {
            AssertEq(BrokerCallOutcome.Succeeded, c.MouseButtonOp(1, MouseButton.Left, BrokerButtonOp.Down).Outcome, "DOWN ok");
            Assert(h.Server.InputCoordinator.IsMouseButtonSubmittedHeld(MouseButton.Left), "Held on broker");
        }
        var sw = Stopwatch.StartNew();
        while (h.Server.InputCoordinator.IsMouseButtonSubmittedHeld(MouseButton.Left) && sw.ElapsedMilliseconds < 1500)
            await Task.Delay(20);
        Assert(!h.Server.InputCoordinator.IsMouseButtonSubmittedHeld(MouseButton.Left), "Broker must release held button when client disconnects");
    }

    private static async Task TestSec19_AuthorizationRevocationAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        AssertEq(BrokerCallOutcome.Succeeded, c.MoveCursorRelative(1, 1, 1).Outcome, "Move before revoke ok");
        h.Authz.RevokeActiveGrant();
        var after = c.MoveCursorRelative(1, 1, 1);
        Assert(after.Outcome != BrokerCallOutcome.Succeeded, "Command after revocation must fail");
    }

    private static async Task TestSec20_BrokerShutdownCleanupAsync()
    {
        var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        c.MouseButtonOp(1, MouseButton.Right, BrokerButtonOp.Down);
        Assert(h.Server.InputCoordinator.IsMouseButtonSubmittedHeld(MouseButton.Right), "Right held");
        await h.DisposeAsync();
        Assert(h.Injector.Buttons.Any(b => b.Btn == MouseButton.Right && !b.Down && b.Ok), "Broker shutdown must emit UP for held button");
    }

    private static void TestSec21_UnsafeDeploymentPathRejected()
    {
        // Current test exe resides in bin\Release (development path, outside C:\Program Files\AndroidRemote) -> MUST fail!
        var r1 = BrokerInstallationValidator.ValidateExecutableDeployment(CurrentExePath);
        Assert(!r1.IsValid && r1.ReasonCode == "UNTRUSTED_DIRECTORY", $"Dev path must fail UNTRUSTED_DIRECTORY, got {r1.ReasonCode}");

        // Staging path in D:\Downloads\AndroidRemote\staging -> MUST fail!
        var r2 = BrokerInstallationValidator.ValidateExecutableDeployment(@"D:\Downloads\AndroidRemote\staging\phase-d-2-1\windows-receiver\AndroidRemote.Receiver.exe");
        Assert(!r2.IsValid && r2.ReasonCode == "UNTRUSTED_DIRECTORY", $"Staging path must fail UNTRUSTED_DIRECTORY, got {r2.ReasonCode}");

        // User-writable temp dir even if passed as expected root -> MUST fail WRITABLE_DIRECTORY_ACL!
        string tmpDir = Path.Combine(Path.GetTempPath(), "AndroidRemote_AclTest_" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(tmpDir);
        string tmpExe = Path.Combine(tmpDir, "dummy.exe");
        File.WriteAllText(tmpExe, "test");
        try
        {
            var r3 = BrokerInstallationValidator.ValidateExecutableDeployment(tmpExe, expectedProtectedRoot: tmpDir, requireAclCheck: true);
            Assert(!r3.IsValid && (r3.ReasonCode == "WRITABLE_DIRECTORY_ACL" || r3.ReasonCode == "WRITABLE_FILE_ACL"),
                $"User-writable directory must fail ACL check, got {r3.ReasonCode}");
        }
        finally
        {
            try { Directory.Delete(tmpDir, true); } catch { }
        }
    }

    private static void TestSec22_ProductionRejectsTestFlags()
    {
        // Invoke production BrokerPipeServer constructor (forces Production mode) with dev path -> ValidateStartupConditions MUST fail closed!
        var authz = new BrokerAuthorizationController();
        var opts = new BrokerServerOptions("test-prod", CurrentUserSid, CurrentWinSession, CurrentExePath, CurrentExePath, TimeSpan.FromSeconds(2));
        using var prodServer = new BrokerPipeServer(opts, authz);
        var check = prodServer.ValidateStartupConditions();
        Assert(!check.IsValid && check.ReasonCode == "UNTRUSTED_DIRECTORY", $"Production mode must fail closed, got {check.ReasonCode}");

        // Verify Program.Main rejects --test-mode
        int exitCode = AndroidRemote.InputBroker.Program.Main(new[] { "--test-mode" });
        AssertEq(2, exitCode, "Production Program.Main must reject test-mode flags with exit code 2");
    }

    private static async Task TestSec23_StaleSessionRejectedAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync(sessionId: 10);
        var stale = c.MoveCursorRelative(9, 1, 1); // Session 9 != active 10
        AssertEq(BrokerCallOutcome.ConfirmedRejected, stale.Outcome, "Stale session must be rejected");
        Assert(stale.Detail.Contains("STALE_SESSION"), $"Got {stale.Detail}");
    }

    private static async Task TestSec24_NonInputCommandsRejectedAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        long seq = 50;
        foreach (string bad in new[] { "EXEC", "SHELL", "POWERSHELL", "REG_SET", "READ_FILE", "SPAWN" })
        {
            var res = c.SendRawForTest($"{bad}|{seq++}|1|calc.exe");
            AssertEq(BrokerCallOutcome.ConfirmedRejected, res.Outcome, $"{bad} must be rejected");
            Assert(res.Detail.Contains("UNKNOWN_COMMAND"), $"Expected UNKNOWN_COMMAND for {bad}, got {res.Detail}");
        }
    }

    // ==================== 20 INPUT & FALLBACK TESTS ====================

    private static async Task TestInp01_MoveAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        AssertEq(BrokerCallOutcome.Succeeded, c.MoveCursorRelative(1, 15, -20).Outcome, "MOVE ok");
        AssertEq(15, h.Injector.TotalDx, "dx"); AssertEq(-20, h.Injector.TotalDy, "dy");
    }

    private static async Task TestInp02_ScrollAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        AssertEq(BrokerCallOutcome.Succeeded, c.ScrollVertical(1, -240).Outcome, "SCROLL ok");
        AssertEq(-240, h.Injector.TotalScroll, "wheelDelta");
    }

    private static async Task TestInp03_MouseDownUpAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        AssertEq(BrokerCallOutcome.Succeeded, c.MouseButtonOp(1, MouseButton.Left, BrokerButtonOp.Down).Outcome, "DOWN ok");
        AssertEq(BrokerCallOutcome.Succeeded, c.MouseButtonOp(1, MouseButton.Left, BrokerButtonOp.Up).Outcome, "UP ok");
        AssertEq(2, h.Injector.Buttons.Count, "2 button events");
    }

    private static async Task TestInp04_MouseClickAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        AssertEq(BrokerCallOutcome.Succeeded, c.MouseButtonOp(1, MouseButton.Right, BrokerButtonOp.Click).Outcome, "CLICK ok");
        AssertEq(2, h.Injector.Buttons.Count, "DOWN + UP emitted");
    }

    private static async Task TestInp05_PersistentDragAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        c.MouseButtonOp(1, MouseButton.Left, BrokerButtonOp.Down);
        c.MoveCursorRelative(1, 10, 5);
        c.MoveCursorRelative(1, 10, 5);
        Assert(h.Server.InputCoordinator.IsMouseButtonSubmittedHeld(MouseButton.Left), "Still held during drag");
        c.MouseButtonOp(1, MouseButton.Left, BrokerButtonOp.Up);
        Assert(!h.Server.InputCoordinator.IsMouseButtonSubmittedHeld(MouseButton.Left), "Released after drag");
    }

    private static async Task TestInp06_ShortcutsAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        AssertEq(BrokerCallOutcome.Succeeded, c.SendAction(1, "COPY").Outcome, "COPY ok");
        AssertEq(BrokerCallOutcome.Succeeded, c.SendVirtualKey(1, "LEFT", 2).Outcome, "Alt+Left ok");
        AssertEq(2, h.Injector.Keys.Count, "2 key sequences");
    }

    private static async Task TestInp07_SpanishUnicodeAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        const string sample = "¡Hola España! áéíóúüñ ¿Qué tal?";
        AssertEq(BrokerCallOutcome.Succeeded, c.SendUnicodeText(1, sample).Outcome, "Spanish Unicode ok");
        AssertEq(sample, h.Injector.UnicodeTexts[0], "Exact UTF-8 Spanish preserved");
    }

    private static async Task TestInp08_BackspaceDeleteAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        AssertEq(BrokerCallOutcome.Succeeded, c.SendVirtualKey(1, "BACKSPACE", 0).Outcome, "BACKSPACE ok");
        AssertEq(BrokerCallOutcome.Succeeded, c.SendVirtualKey(1, "DELETE", 0).Outcome, "DELETE ok");
        AssertEq(2, h.Injector.Keys.Count, "2 key sequences");
    }

    private static async Task TestInp09_FailedMouseDownAsync()
    {
        await using var h = new BrokerHarness();
        h.Injector.FailDown = true;
        using var c = await h.ConnectAuthorizedAsync();
        AssertEq(BrokerCallOutcome.ConfirmedRejected, c.MouseButtonOp(1, MouseButton.Left, BrokerButtonOp.Down).Outcome, "Failed DOWN");
        Assert(!h.Server.InputCoordinator.IsMouseButtonSubmittedHeld(MouseButton.Left), "Must NOT be tracked held");
    }

    private static async Task TestInp10_FailedMouseUpAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        c.MouseButtonOp(1, MouseButton.Left, BrokerButtonOp.Down);
        h.Injector.FailUp = true;
        AssertEq(BrokerCallOutcome.ConfirmedRejected, c.MouseButtonOp(1, MouseButton.Left, BrokerButtonOp.Up).Outcome, "Failed UP");
        Assert(h.Server.InputCoordinator.HasPendingMouseRelease(MouseButton.Left), "Pending UP preserved on broker");
    }

    private static async Task TestInp11_PartialKeyboardRecoveryAsync()
    {
        await using var h = new BrokerHarness();
        int n = 0;
        h.Injector.KeyHandler = steps => (++n == 1)
            ? new InputInjectionResult(2, (uint)steps.Length, 5)
            : new InputInjectionResult((uint)steps.Length, (uint)steps.Length, 0);
        using var c = await h.ConnectAuthorizedAsync();
        AssertEq(BrokerCallOutcome.ConfirmedRejected, c.SendAction(1, "COPY").Outcome, "Partial COPY reports fail");
        AssertEq(2, h.Injector.Keys.Count, "Immediate reverse KEYUP executed");
        Assert(!h.Server.InputCoordinator.HasPendingCleanup, "Immediate recovery cleared pending keys");
    }

    private static async Task TestInp12_DeferredReleaseRecoveryAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        c.MouseButtonOp(1, MouseButton.Left, BrokerButtonOp.Down);
        h.Injector.FailUp = true;
        c.MouseButtonOp(1, MouseButton.Left, BrokerButtonOp.Up);
        Assert(h.Server.InputCoordinator.HasPendingMouseRelease(MouseButton.Left), "Pending UP");
        h.Injector.FailUp = false;
        var sw = Stopwatch.StartNew();
        while (h.Server.InputCoordinator.HasPendingCleanup && sw.ElapsedMilliseconds < 1500) await Task.Delay(20);
        Assert(!h.Server.InputCoordinator.HasPendingCleanup, "Deferred UP recovered automatically");
    }

    private static async Task TestInp13_DisconnectDuringDragAsync()
    {
        await using var h = new BrokerHarness();
        using (var c = await h.ConnectAuthorizedAsync())
        {
            c.MouseButtonOp(1, MouseButton.Middle, BrokerButtonOp.Down);
            c.MoveCursorRelative(1, 8, 8);
        }
        var sw = Stopwatch.StartNew();
        while (h.Server.InputCoordinator.IsMouseButtonSubmittedHeld(MouseButton.Middle) && sw.ElapsedMilliseconds < 1500) await Task.Delay(20);
        Assert(!h.Server.InputCoordinator.IsMouseButtonSubmittedHeld(MouseButton.Middle), "Middle button released on disconnect");
    }

    private static void TestInp14_BrokerFailureDuringClickNoDuplicate()
    {
        var stdInj = new SimulatedInjector();
        using var adapter = new BrokerFallbackInputAdapter(stdInj);
        var fakeBroker = new FakeBrokerClient();
        adapter.BeginSession(1, "dev-1");
        Assert(adapter.TryAttachBroker(fakeBroker), "Attach broker");

        fakeBroker.NextOutcome = BrokerCallOutcome.AmbiguousTimeout;
        bool ok = adapter.MouseButtonOperation(1, MouseButton.Left, BrokerButtonOp.Click, out _);
        Assert(!ok, "Ambiguous click returns false");
        AssertEq(ActiveInputBackend.Standard, adapter.ActiveBackend, "Fell back to Standard");
        AssertEq(0, stdInj.Buttons.Count, "MUST NOT duplicate click on Standard injector!");
        Assert(adapter.HasUnresolvedElevatedCleanup, "Unresolved elevated cleanup flag set");
    }

    private static void TestInp15_AmbiguousTimeoutNoReplay()
    {
        var stdInj = new SimulatedInjector();
        using var adapter = new BrokerFallbackInputAdapter(stdInj);
        var fakeBroker = new FakeBrokerClient();
        adapter.BeginSession(1, "dev-1");
        adapter.TryAttachBroker(fakeBroker);

        fakeBroker.NextOutcome = BrokerCallOutcome.AmbiguousTimeout;
        adapter.MoveCursorRelative(1, 50, 50);
        AssertEq(0, stdInj.Moves, "Ambiguous MOVE must not replay on Standard");
        // Subsequent moves now work normally on Standard!
        adapter.MoveCursorRelative(1, 5, 5);
        AssertEq(1, stdInj.Moves, "Subsequent moves work on Standard");
    }

    private static void TestInp16_NoDuplicateTextAfterFallback()
    {
        var stdInj = new SimulatedInjector();
        using var adapter = new BrokerFallbackInputAdapter(stdInj);
        var fakeBroker = new FakeBrokerClient();
        adapter.BeginSession(1, "dev-1");
        adapter.TryAttachBroker(fakeBroker);

        fakeBroker.NextOutcome = BrokerCallOutcome.AmbiguousTimeout;
        Assert(!adapter.SendUnicodeText(1, "hola", out _), "Ambiguous text returns false");
        AssertEq(0, stdInj.UnicodeTexts.Count, "MUST NOT duplicate text on Standard after AmbiguousTimeout");
    }

    private static void TestInp17_BackendTransitionHeldButtons()
    {
        var stdInj = new SimulatedInjector();
        using var adapter = new BrokerFallbackInputAdapter(stdInj);
        var fakeBroker = new FakeBrokerClient();
        adapter.BeginSession(1, "dev-1");
        adapter.MouseButtonOperation(1, MouseButton.Left, BrokerButtonOp.Down, out _);
        Assert(adapter.StandardCoordinator.IsMouseButtonSubmittedHeld(MouseButton.Left), "Held on Standard");

        Assert(adapter.TryAttachBroker(fakeBroker), "Transition to Broker releases Standard held button cleanly");
        Assert(!adapter.StandardCoordinator.IsMouseButtonSubmittedHeld(MouseButton.Left), "Standard held button released before transfer");

        adapter.MouseButtonOperation(1, MouseButton.Right, BrokerButtonOp.Down, out _);
        adapter.DetachBrokerCleanly();
        AssertEq(1, fakeBroker.ReleaseAllCalls, "Clean detach called ReleaseAll on Broker");
        AssertEq(ActiveInputBackend.Standard, adapter.ActiveBackend, "Back on Standard");
    }

    private static void TestInp18_BackendTransitionPendingModifiers()
    {
        var stdInj = new SimulatedInjector();
        int n = 0;
        stdInj.KeyHandler = steps => (++n == 1)
            ? new InputInjectionResult(1, (uint)steps.Length, 5)
            : new InputInjectionResult(0, (uint)steps.Length, 5);
        using var adapter = new BrokerFallbackInputAdapter(stdInj);
        var fakeBroker = new FakeBrokerClient();
        adapter.BeginSession(1, "dev-1");
        adapter.SendVirtualKey(1, "C", 1, out _); // Ctrl+C partial -> Ctrl pending release
        Assert(adapter.StandardCoordinator.HasPendingCleanup, "Standard has pending modifier release");
        Assert(!adapter.TryAttachBroker(fakeBroker), "Transition to Broker must be postponed while Standard has unresolved pending modifiers");
    }

    private static async Task TestInp19_SessionRevocationDuringInputAsync()
    {
        await using var h = new BrokerHarness();
        using var c = await h.ConnectAuthorizedAsync();
        AssertEq(BrokerCallOutcome.Succeeded, c.MoveCursorRelative(1, 3, 3).Outcome, "Move before revoke");
        h.Authz.RevokeActiveGrant();
        var after = c.MoveCursorRelative(1, 3, 3);
        Assert(after.Outcome != BrokerCallOutcome.Succeeded, "Revocation stops active input immediately");
    }

    private static async Task TestInp20_PerformanceBenchmarkAsync()
    {
        await using var h = new BrokerHarness(maxCmdPerSec: 100_000);
        using var c = await h.ConnectAuthorizedAsync();

        const int N = 2000;
        var latenciesUs = new double[N];
        var proc = Process.GetCurrentProcess();
        TimeSpan cpuBefore = proc.TotalProcessorTime;
        var totalSw = Stopwatch.StartNew();

        for (int i = 0; i < N; i++)
        {
            long t0 = Stopwatch.GetTimestamp();
            var r = (i % 20 == 0)
                ? c.ScrollVertical(1, 120)
                : c.MoveCursorRelative(1, 2, -1);
            long t1 = Stopwatch.GetTimestamp();
            AssertEq(BrokerCallOutcome.Succeeded, r.Outcome, $"Benchmark op {i} failed");
            latenciesUs[i] = ((t1 - t0) * 1_000_000.0) / Stopwatch.Frequency;
        }

        totalSw.Stop();
        TimeSpan cpuAfter = proc.TotalProcessorTime;
        Array.Sort(latenciesUs);

        double avg = latenciesUs.Average();
        double p50 = latenciesUs[N / 2];
        double p95 = latenciesUs[(int)(N * 0.95)];
        double p99 = latenciesUs[(int)(N * 0.99)];
        double max = latenciesUs[N - 1];
        double throughput = N / totalSw.Elapsed.TotalSeconds;
        double cpuPct = ((cpuAfter - cpuBefore).TotalMilliseconds / Math.Max(1.0, totalSw.Elapsed.TotalMilliseconds)) * 100.0;

        Console.WriteLine($"       [IPC_PERF] N={N} (MOVE+SCROLL) | avg={avg:F1}us p50={p50:F1}us p95={p95:F1}us p99={p99:F1}us max={max:F1}us | throughput={throughput:F0} cmd/s | cpu={cpuPct:F1}% | maxPending=1");
        Assert(avg < 5000.0, $"IPC average latency too high: {avg:F1}us");
    }
}

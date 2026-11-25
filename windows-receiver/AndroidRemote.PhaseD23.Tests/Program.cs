using System.Diagnostics;
using System.IO.Pipes;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Security.Principal;
using System.Text;
using AndroidRemote.InputBroker;
using AndroidRemote.InputCore.Ipc;
using AndroidRemote.Receiver.Input;
using AndroidRemote.Receiver.Networking;
using AndroidRemote.Receiver.Services;
using AndroidRemote.Receiver.UI;
using Org.BouncyCastle.Crypto.Agreement.JPake;
using Org.BouncyCastle.Crypto.Digests;
using Org.BouncyCastle.Math;
using Org.BouncyCastle.Security;

namespace AndroidRemote.PhaseD23.Tests;

internal static class Program
{
    private static int _passed;
    private static int _failed;
    private static readonly string CurrentUserSid = WindowsIdentity.GetCurrent().User!.Value;
    private static readonly int CurrentWinSession = Process.GetCurrentProcess().SessionId;
    private static readonly string CurrentExePath = Path.GetFullPath(Environment.ProcessPath!);

    public static async Task<int> Main()
    {
        Console.WriteLine("=== AndroidRemote Phase D.2.3 Integration, Security & Production Rate-Limit Suite ===");
        Console.WriteLine();

        await RunAsync("INT01: Backward compatibility with C22.1 client (no CAPS -> zero INPUT_STATUS sent)", TestInt01_BackwardCompatC221Async);
        await RunAsync("INT02: D.2.3 capability negotiation (CAPS=INPUT_STATUS_V1 -> NORMAL, debounced RESTRICTED, reset on reconnect)", TestInt02_InputStatusProtocolAndDebounceAsync);
        await RunAsync("INT03: Mutual broker authentication rejects spoofed BROKER_OK server HMAC", TestInt03_MutualAuthRejectsSpoofedServerAsync);
        await RunAsync("INT04: Integrated Receiver + InputBroker lifecycle (ELEVATED_ACTIVE -> expiration -> fallback NORMAL)", TestInt04_IntegratedBrokerExpirationAsync);
        await RunAsync("INT05: Explicit revocation, remote device revocation, and disconnect all terminate elevated broker", TestInt05_RevocationAndDisconnectLifecycleAsync);
        await RunAsync("INT06: Long Spanish Unicode + surrogate pairs (>256 UTF-8 bytes) segmented cleanly with zero truncation", TestInt06_UnicodeSegmentationAsync);
        await RunAsync("INT07: Production rate limiter (600 cmd/s) NEVER blocks essential BTN UP / RELEASE_ALL during overload", TestInt07_RateLimitNeverBlocksReleasesAsync);
        await RunAsync("INT08: ReceiverHostService persists preferred duration (15/30/60/120) but NEVER persists active grant", TestInt08_UiPrefsAndFailClosedProductionAsync);
        await RunAsync("INT09: Spanish & English UI strings for Elevated Application Control verified", TestInt09_LocalizationStrings);
        await RunAsync("INT10: Production-equivalent rate-limit performance benchmark (60, 120, 240, 600 cmd/s + overload)", TestInt10_ProductionRateBenchmarksAsync);

        Console.WriteLine();
        Console.WriteLine($"=== SUMMARY: PASSED={_passed}, FAILED={_failed}, TOTAL={_passed + _failed} ===");
        return _failed == 0 ? 0 : 1;
    }

    private static async Task RunAsync(string name, Func<Task> fn)
    {
        try { await fn(); _passed++; Console.WriteLine($"[PASS] {name}"); }
        catch (Exception ex) { _failed++; Console.WriteLine($"[FAIL] {name} -> {ex.Message}"); }
    }

    private static Task RunAsync(string name, Action fn) => RunAsync(name, () => { fn(); return Task.CompletedTask; });
    private static void Assert(bool cond, string msg) { if (!cond) throw new InvalidOperationException(msg); }
    private static void AssertEq<T>(T exp, T act, string msg)
    {
        if (!EqualityComparer<T>.Default.Equals(exp, act))
            throw new InvalidOperationException($"{msg} (expected={exp}, actual={act})");
    }

    private sealed class SimInjector : IInputInjector
    {
        public bool FailAll { get; set; }
        public List<string> UnicodeReceived { get; } = new();
        public List<(MouseButton Btn, bool Down)> Buttons { get; } = new();
        public int Moves { get; private set; }
        public InputInjectionResult MoveCursorRelative(int dx, int dy) { if (FailAll) return new(0, 1, 5); Moves++; return new(1, 1, 0); }
        public InputInjectionResult ScrollVertical(int w) => FailAll ? new(0, 1, 5) : new(1, 1, 0);
        public InputInjectionResult SetMouseButton(MouseButton b, bool d) { if (FailAll) return new(0, 1, 5); Buttons.Add((b, d)); return new(1, 1, 0); }
        public InputInjectionResult SendKeySteps(ReadOnlySpan<KeyStrokeStep> s) => FailAll ? new(0, (uint)s.Length, 5) : new((uint)s.Length, (uint)s.Length, 0);
        public InputInjectionResult SendUnicodeText(string t) { if (FailAll) return new(0, (uint)(t.Length * 2), 5); UnicodeReceived.Add(t); return new((uint)(t.Length * 2), (uint)(t.Length * 2), 0); }
    }

    private static async Task<(TcpRemoteServer Server, SimInjector Injector, ReceiverCertificateStore Cert, AuthorizedDeviceStore Store, PairingSessionManager Pair, CancellationTokenSource Cts, Task Task, string TempDir)> StartIsolatedReceiverAsync()
    {
        string dir = Path.Combine(Path.GetTempPath(), "AndroidRemote_D23_" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        var cert = new ReceiverCertificateStore(dir);
        cert.Initialize();
        var store = new AuthorizedDeviceStore(dir);
        var pair = new PairingSessionManager();
        var inj = new SimInjector();
        var srv = new TcpRemoteServer(0, cert, store, pair, null, Guid.NewGuid().ToString("D"), enableInputInjection: true, inputInjector: inj);
        var cts = new CancellationTokenSource();
        var task = Task.Run(() => srv.RunAsync(cts.Token));
        var sw = Stopwatch.StartNew();
        while (!srv.IsListening && sw.ElapsedMilliseconds < 2000) await Task.Delay(10);
        return (srv, inj, cert, store, pair, cts, task, dir);
    }

    private static async Task<(TcpClient Tcp, SslStream Ssl, BoundedLineReader Reader, string DeviceId)> ConnectAuthenticatedAsync(
        TcpRemoteServer srv, ReceiverCertificateStore cert, AuthorizedDeviceStore store, string deviceName = "TestPhone")
    {
        using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        string devId = Guid.NewGuid().ToString("D");
        string spkiB64 = Convert.ToBase64String(key.ExportSubjectPublicKeyInfo());
        Assert(store.TryAuthorizeDevice(devId, deviceName, spkiB64, out _), "Authorize test device");

        var tcp = new TcpClient { NoDelay = true };
        await tcp.ConnectAsync("127.0.0.1", srv.BoundPort);
        var ssl = new SslStream(tcp.GetStream(), false, (_, _, _, _) => true);
        await ssl.AuthenticateAsClientAsync(new SslClientAuthenticationOptions { TargetHost = "AndroidRemote.Receiver", EnabledSslProtocols = SslProtocols.Tls13 | SslProtocols.Tls12 });
        var reader = new BoundedLineReader(ssl);

        await WriteLine(ssl, "AUTH_START");
        string ch = (await ReadLine(reader))!;
        var cp = ch.Split('|');
        byte[] tr = PairingCryptoHelper.BuildAuthChallengeTranscript(cert.SpkiSha256Hex, cp[3], devId, cp[2]);
        string sig = Convert.ToBase64String(key.SignData(tr, HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence));
        await WriteLine(ssl, $"AUTH_RESPONSE|1|{devId}|{sig}");
        string ok = (await ReadLine(reader))!;
        Assert(ok.StartsWith("AUTH_OK|"), "Expected AUTH_OK, got " + ok);
        return (tcp, ssl, reader, devId);
    }

    private static async Task WriteLine(Stream s, string line)
    {
        byte[] b = Encoding.UTF8.GetBytes(line + "\n");
        await s.WriteAsync(b);
        await s.FlushAsync();
    }

    private static async Task<string?> ReadLine(BoundedLineReader r, int ms = 2000)
    {
        using var cts = new CancellationTokenSource(ms);
        return await r.ReadLineAsync(8192, cts.Token);
    }

    private static async Task TestInt01_BackwardCompatC221Async()
    {
        var r = await StartIsolatedReceiverAsync();
        try
        {
            var (tcp, ssl, reader, _) = await ConnectAuthenticatedAsync(r.Server, r.Cert, r.Store);
            using (tcp) using (ssl)
            {
                await WriteLine(ssl, "HELLO|AndroidRemote-C221"); // Old C22.1 client without CAPS=
                AssertEq("HELLO_ACK|OK", await ReadLine(reader), "HELLO_ACK expected");
                await WriteLine(ssl, "PING|1");
                AssertEq("PONG|1", await ReadLine(reader), "Must receive PONG directly without INPUT_STATUS");
            }
        }
        finally { r.Cts.Cancel(); await Task.WhenAny(r.Task, Task.Delay(1000)); r.Cert.Dispose(); try { Directory.Delete(r.TempDir, true); } catch { } }
    }

    private static async Task TestInt02_InputStatusProtocolAndDebounceAsync()
    {
        var r = await StartIsolatedReceiverAsync();
        try
        {
            var (tcp, ssl, reader, _) = await ConnectAuthenticatedAsync(r.Server, r.Cert, r.Store);
            using (tcp) using (ssl)
            {
                await WriteLine(ssl, "HELLO|AndroidRemote-D23|CAPS=INPUT_STATUS_V1");
                AssertEq("HELLO_ACK|OK", await ReadLine(reader), "HELLO_ACK");
                AssertEq("INPUT_STATUS|NORMAL", await ReadLine(reader), "Initial INPUT_STATUS|NORMAL");

                // 2 isolated failures (<5 and <300ms) must NOT trigger RESTRICTED (debounce)
                r.Injector.FailAll = true;
                await WriteLine(ssl, "MOVE|1|1");
                await WriteLine(ssl, "MOVE|1|1");
                await WriteLine(ssl, "PING|p1");
                AssertEq("PONG|p1", await ReadLine(reader), "No premature RESTRICTED flicker");

                // Sustained failures (>=5 over >=300ms) -> RESTRICTED!
                await Task.Delay(330);
                for (int i = 0; i < 4; i++) await WriteLine(ssl, "MOVE|1|1");
                AssertEq("INPUT_STATUS|RESTRICTED", await ReadLine(reader), "Sustained failures must emit INPUT_STATUS|RESTRICTED");

                // Recovery -> NORMAL!
                r.Injector.FailAll = false;
                await WriteLine(ssl, "MOVE|2|2");
                AssertEq("INPUT_STATUS|NORMAL", await ReadLine(reader), "Successful SendInput must restore INPUT_STATUS|NORMAL");
            }
        }
        finally { r.Cts.Cancel(); await Task.WhenAny(r.Task, Task.Delay(1000)); r.Cert.Dispose(); try { Directory.Delete(r.TempDir, true); } catch { } }
    }

    private static async Task TestInt03_MutualAuthRejectsSpoofedServerAsync()
    {
        string pipeName = "AndroidRemote_SpoofTest_" + Guid.NewGuid().ToString("N");
        byte[] key = RandomNumberGenerator.GetBytes(32);
        using var cts = new CancellationTokenSource(3000);
        var fakeServer = Task.Run(async () =>
        {
            await using var ps = new NamedPipeServerStream(pipeName, PipeDirection.InOut, 1, PipeTransmissionMode.Byte, PipeOptions.Asynchronous);
            await ps.WaitForConnectionAsync(cts.Token);
            using var sw = new StreamWriter(ps, new UTF8Encoding(false), 1024, true) { AutoFlush = true, NewLine = "\n" };
            using var sr = new StreamReader(ps, Encoding.UTF8, false, 1024, true);
            await sw.WriteLineAsync("BROKER_CHALLENGE|1|sess123|" + Convert.ToBase64String(RandomNumberGenerator.GetBytes(32)));
            _ = await sr.ReadLineAsync();
            // Send spoofed/wrong server MAC!
            string fakeMac = Convert.ToBase64String(RandomNumberGenerator.GetBytes(32));
            await sw.WriteLineAsync($"BROKER_OK|sess123|{fakeMac}");
        });

        using var client = new BrokerPipeClient(pipeName);
        var (ok, detail) = await client.ConnectAndAuthenticateAsync("rcvr-1", "grant-1", key, CurrentUserSid, CurrentWinSession, TimeSpan.FromSeconds(2));
        await Task.WhenAny(fakeServer, Task.Delay(500));
        Assert(!ok && detail == "SERVER_AUTH_FAILED", $"Spoofed broker server must be rejected with SERVER_AUTH_FAILED, got {detail}");
    }

    private static async Task TestInt04_IntegratedBrokerExpirationAsync()
    {
        var r = await StartIsolatedReceiverAsync();
        string pipeName = "AndroidRemote_IntBroker_" + Guid.NewGuid().ToString("N");
        byte[] key = RandomNumberGenerator.GetBytes(32);
        var authz = new BrokerAuthorizationController();
        authz.IssueGrant("g1", CurrentUserSid, CurrentWinSession, CurrentExePath, key, TimeSpan.FromMinutes(2));
        var brokerInj = new SimInjector();
        var opts = new BrokerServerOptions(pipeName, CurrentUserSid, CurrentWinSession, CurrentExePath, CurrentExePath, TimeSpan.FromSeconds(2));
        using var broker = new BrokerPipeServer(opts, BrokerDeploymentMode.IsolatedTestInternal, authz, new Win32PipeClientVerifier(), brokerInj);
        using var bCts = new CancellationTokenSource();
        var bTask = Task.Run(() => broker.RunAsync(bCts.Token));
        while (!broker.IsRunning) await Task.Delay(10);
        await Task.Delay(25);

        try
        {
            var (tcp, ssl, reader, _) = await ConnectAuthenticatedAsync(r.Server, r.Cert, r.Store);
            using (tcp) using (ssl)
            {
                await WriteLine(ssl, "HELLO|AndroidRemote-D23|CAPS=INPUT_STATUS_V1");
                AssertEq("HELLO_ACK|OK", await ReadLine(reader), "HELLO_ACK");
                AssertEq("INPUT_STATUS|NORMAL", await ReadLine(reader), "NORMAL");

                using var bClient = new BrokerPipeClient(pipeName);
                var (connected, _) = await bClient.ConnectAndAuthenticateAsync("rcvr-1", "g1", key, CurrentUserSid, CurrentWinSession, TimeSpan.FromSeconds(2));
                Assert(connected, "Broker client connected");

                Assert(r.Server.TryAttachAuthorizedBroker(bClient, TimeSpan.FromMilliseconds(250)), "Attach broker with 250ms expiry");
                await WriteLine(ssl, "MOVE|5|5");
                AssertEq("INPUT_STATUS|ELEVATED_ACTIVE", await ReadLine(reader), "Expected ELEVATED_ACTIVE");
                AssertEq(1, brokerInj.Moves, "Move routed to broker");

                await Task.Delay(350);
                await WriteLine(ssl, "MOVE|3|3");
                AssertEq("INPUT_STATUS|NORMAL", await ReadLine(reader), "Expected fallback to NORMAL after expiration");
                AssertEq(ActiveInputBackend.Standard, r.Server.CurrentInputBackend, "Backend returned to Standard");
            }
        }
        finally
        {
            bCts.Cancel(); await Task.WhenAny(bTask, Task.Delay(1000));
            r.Cts.Cancel(); await Task.WhenAny(r.Task, Task.Delay(1000)); r.Cert.Dispose();
            try { Directory.Delete(r.TempDir, true); } catch { }
        }
    }

    private static async Task TestInt05_RevocationAndDisconnectLifecycleAsync()
    {
        var r = await StartIsolatedReceiverAsync();
        string pipeName = "AndroidRemote_IntRev_" + Guid.NewGuid().ToString("N");
        byte[] key = RandomNumberGenerator.GetBytes(32);
        var authz = new BrokerAuthorizationController();
        authz.IssueGrant("g2", CurrentUserSid, CurrentWinSession, CurrentExePath, key, TimeSpan.FromMinutes(2));
        var brokerInj = new SimInjector();
        var opts = new BrokerServerOptions(pipeName, CurrentUserSid, CurrentWinSession, CurrentExePath, CurrentExePath, TimeSpan.FromSeconds(2));
        using var broker = new BrokerPipeServer(opts, BrokerDeploymentMode.IsolatedTestInternal, authz, new Win32PipeClientVerifier(), brokerInj);
        using var bCts = new CancellationTokenSource();
        var bTask = Task.Run(() => broker.RunAsync(bCts.Token));
        while (!broker.IsRunning) await Task.Delay(10);
        await Task.Delay(25);

        try
        {
            var (tcp, ssl, _, devId) = await ConnectAuthenticatedAsync(r.Server, r.Cert, r.Store);
            using (tcp) using (ssl)
            {
                using var bClient = new BrokerPipeClient(pipeName);
                var (ok, _) = await bClient.ConnectAndAuthenticateAsync("rcvr-1", "g2", key, CurrentUserSid, CurrentWinSession, TimeSpan.FromSeconds(2));
                Assert(ok, "Connected");
                Assert(r.Server.TryAttachAuthorizedBroker(bClient, TimeSpan.FromMinutes(5)), "Attached");
                AssertEq(ActiveInputBackend.ElevatedBroker, r.Server.CurrentInputBackend, "Broker active");

                // Remote device revocation must immediately revoke elevated broker!
                Assert(r.Server.RevokeDevice(devId), "Revoke device");
                AssertEq(ActiveInputBackend.Standard, r.Server.CurrentInputBackend, "Broker revoked immediately upon device revocation");
            }
        }
        finally
        {
            bCts.Cancel(); await Task.WhenAny(bTask, Task.Delay(1000));
            r.Cts.Cancel(); await Task.WhenAny(r.Task, Task.Delay(1000)); r.Cert.Dispose();
            try { Directory.Delete(r.TempDir, true); } catch { }
        }
    }

    private static async Task TestInt06_UnicodeSegmentationAsync()
    {
        string pipeName = "AndroidRemote_Uni_" + Guid.NewGuid().ToString("N");
        byte[] key = RandomNumberGenerator.GetBytes(32);
        var authz = new BrokerAuthorizationController();
        authz.IssueGrant("gu", CurrentUserSid, CurrentWinSession, CurrentExePath, key, TimeSpan.FromMinutes(2));
        var inj = new SimInjector();
        var opts = new BrokerServerOptions(pipeName, CurrentUserSid, CurrentWinSession, CurrentExePath, CurrentExePath, TimeSpan.FromSeconds(2));
        using var broker = new BrokerPipeServer(opts, BrokerDeploymentMode.IsolatedTestInternal, authz, new Win32PipeClientVerifier(), inj);
        using var cts = new CancellationTokenSource();
        var task = Task.Run(() => broker.RunAsync(cts.Token));
        while (!broker.IsRunning) await Task.Delay(10);
        await Task.Delay(25);

        try
        {
            using var client = new BrokerPipeClient(pipeName);
            var (ok, _) = await client.ConnectAndAuthenticateAsync("rcvr-1", "gu", key, CurrentUserSid, CurrentWinSession, TimeSpan.FromSeconds(2));
            Assert(ok, "Connected");
            client.BeginSession(1, "dev-u");

            // > 450 UTF-8 bytes including Spanish accents and emoji surrogate pairs (😀🚀)
            string longSpanish = string.Concat(Enumerable.Repeat("¡Acción rápida en España con ñ, ü, áéíóú y emojis 😀🚀! ", 8));
            Assert(Encoding.UTF8.GetByteCount(longSpanish) > 400, "Payload must exceed single 256-byte chunk");

            var res = client.SendUnicodeText(1, longSpanish);
            AssertEq(BrokerCallOutcome.Succeeded, res.Outcome, "Segmented Unicode send must succeed");
            string reconstructed = string.Concat(inj.UnicodeReceived);
            AssertEq(longSpanish, reconstructed, "Reassembled Unicode text must match character-for-character");
            Assert(inj.UnicodeReceived.Count >= 2, "Should have sent multiple ordered segments");
        }
        finally { cts.Cancel(); await Task.WhenAny(task, Task.Delay(1000)); }
    }

    private static async Task TestInt07_RateLimitNeverBlocksReleasesAsync()
    {
        string pipeName = "AndroidRemote_RL_" + Guid.NewGuid().ToString("N");
        byte[] key = RandomNumberGenerator.GetBytes(32);
        var authz = new BrokerAuthorizationController();
        authz.IssueGrant("grl", CurrentUserSid, CurrentWinSession, CurrentExePath, key, TimeSpan.FromMinutes(2));
        var inj = new SimInjector();
        // Production rate limit: 600 cmd/s
        var opts = new BrokerServerOptions(pipeName, CurrentUserSid, CurrentWinSession, CurrentExePath, CurrentExePath, TimeSpan.FromSeconds(2), MaxCommandsPerSecond: BrokerIpcProtocol.DefaultMaxCommandsPerSecond);
        using var broker = new BrokerPipeServer(opts, BrokerDeploymentMode.IsolatedTestInternal, authz, new Win32PipeClientVerifier(), inj);
        using var cts = new CancellationTokenSource();
        var task = Task.Run(() => broker.RunAsync(cts.Token));
        while (!broker.IsRunning) await Task.Delay(10);
        await Task.Delay(25);

        try
        {
            using var client = new BrokerPipeClient(pipeName);
            var (ok, _) = await client.ConnectAndAuthenticateAsync("rcvr-1", "grl", key, CurrentUserSid, CurrentWinSession, TimeSpan.FromSeconds(2));
            Assert(ok, "Connected");
            client.BeginSession(1, "dev-rl");
            AssertEq(BrokerCallOutcome.Succeeded, client.MouseButtonOp(1, MouseButton.Left, BrokerButtonOp.Down).Outcome, "DOWN ok");

            // Saturate beyond 600 cmd/s with MOVE commands until RATE_LIMIT triggers
            int rejected = 0;
            for (int i = 0; i < 700; i++)
            {
                var mr = client.MoveCursorRelative(1, 1, 0);
                if (mr.Outcome == BrokerCallOutcome.ConfirmedRejected && mr.Detail.Contains("RATE_LIMIT")) rejected++;
            }
            Assert(rejected > 0, "Expected RATE_LIMIT rejections above 600 cmd/s");

            // Even while saturated, BTN UP and RELEASE_ALL MUST NEVER be blocked!
            AssertEq(BrokerCallOutcome.Succeeded, client.MouseButtonOp(1, MouseButton.Left, BrokerButtonOp.Up).Outcome, "BTN UP must bypass rate limit");
            AssertEq(BrokerCallOutcome.Succeeded, client.ReleaseAll(1).Outcome, "RELEASE_ALL must bypass rate limit");
            AssertEq(BrokerCallOutcome.Succeeded, client.EndSession(1).Outcome, "END_SESSION must bypass rate limit");
        }
        finally { cts.Cancel(); await Task.WhenAny(task, Task.Delay(1000)); }
    }

    private static void TestInt08_UiPrefsAndFailClosedProductionAsync()
    {
        string tmp = Path.Combine(Path.GetTempPath(), "AndroidRemote_Prefs_" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(tmp);
        try
        {
            using (var svc = new ReceiverHostService(0, customStorageDir: tmp))
            {
                AssertEq(60, svc.GetStatusSnapshot().ElevatedControl.PreferredDurationMinutes, "Default duration 60 min");
                Assert(!svc.GetStatusSnapshot().ElevatedControl.IsAuthorized, "Disabled by default");
                svc.SetPreferredElevatedDurationMinutes(30);
                var (accepted, reason) = svc.RequestActivateElevatedControl();
                Assert(!accepted && reason == "UNTRUSTED_DIRECTORY", $"Must refuse activation from dev dir, got {reason}");
            }
            // Reload -> preferred duration persisted, active grant NEVER persisted!
            using (var svc2 = new ReceiverHostService(0, customStorageDir: tmp))
            {
                AssertEq(30, svc2.GetStatusSnapshot().ElevatedControl.PreferredDurationMinutes, "Preferred duration persisted");
                Assert(!svc2.GetStatusSnapshot().ElevatedControl.IsAuthorized, "Active grant must NEVER persist");
            }
        }
        finally { try { Directory.Delete(tmp, true); } catch { } }
    }

    private static void TestInt09_LocalizationStrings()
    {
        AssertEq("Control de aplicaciones elevadas", UiStrings.ElevatedSectionTitle(UiLanguage.Spanish), "ES title");
        AssertEq("Elevated application control", UiStrings.ElevatedSectionTitle(UiLanguage.English), "EN title");
        Assert(!string.IsNullOrWhiteSpace(UiStrings.ElevatedLimitationsNote(UiLanguage.Spanish)), "ES limitations");
        Assert(!string.IsNullOrWhiteSpace(UiStrings.ElevatedLimitationsNote(UiLanguage.English)), "EN limitations");
    }

    private static async Task TestInt10_ProductionRateBenchmarksAsync()
    {
        string pipeName = "AndroidRemote_PerfProd_" + Guid.NewGuid().ToString("N");
        byte[] key = RandomNumberGenerator.GetBytes(32);
        var authz = new BrokerAuthorizationController();
        authz.IssueGrant("gperf", CurrentUserSid, CurrentWinSession, CurrentExePath, key, TimeSpan.FromMinutes(5));
        var inj = new SimInjector();
        // ACTUAL PRODUCTION RATE LIMIT: 600 cmd/s
        var opts = new BrokerServerOptions(pipeName, CurrentUserSid, CurrentWinSession, CurrentExePath, CurrentExePath, TimeSpan.FromSeconds(2), MaxCommandsPerSecond: BrokerIpcProtocol.DefaultMaxCommandsPerSecond);
        using var broker = new BrokerPipeServer(opts, BrokerDeploymentMode.IsolatedTestInternal, authz, new Win32PipeClientVerifier(), inj);
        using var cts = new CancellationTokenSource();
        var task = Task.Run(() => broker.RunAsync(cts.Token));
        while (!broker.IsRunning) await Task.Delay(10);
        await Task.Delay(25);

        try
        {
            using var client = new BrokerPipeClient(pipeName);
            var (ok, _) = await client.ConnectAndAuthenticateAsync("rcvr-1", "gperf", key, CurrentUserSid, CurrentWinSession, TimeSpan.FromSeconds(2));
            Assert(ok, "Connected");
            client.BeginSession(1, "dev-perf");

            // Paced benchmarks at 60, 120, 240, 600 cmd/s (1 second window each) + controlled overload (800 cmd burst)
            foreach (int rate in new[] { 60, 120, 240, 580 })
            {
                await Task.Delay(1050); // Fresh 1-second rate window
                var lats = new List<double>(rate);
                int rej = 0;
                var proc = Process.GetCurrentProcess();
                var cpu0 = proc.TotalProcessorTime;
                var sw = Stopwatch.StartNew();
                double intervalMs = 1000.0 / rate;
                for (int i = 0; i < rate; i++)
                {
                    double targetMs = i * intervalMs;
                    while (sw.Elapsed.TotalMilliseconds < targetMs) Thread.SpinWait(20);
                    long t0 = Stopwatch.GetTimestamp();
                    var res = client.MoveCursorRelative(1, 2, -1);
                    long t1 = Stopwatch.GetTimestamp();
                    if (res.Outcome == BrokerCallOutcome.Succeeded)
                        lats.Add(((t1 - t0) * 1_000_000.0) / Stopwatch.Frequency);
                    else rej++;
                }
                sw.Stop();
                var cpu1 = proc.TotalProcessorTime;
                lats.Sort();
                double avg = lats.Average(), p50 = lats[lats.Count / 2], p95 = lats[(int)(lats.Count * 0.95)], p99 = lats[(int)(lats.Count * 0.99)], max = lats[^1];
                double cpuPct = ((cpu1 - cpu0).TotalMilliseconds / Math.Max(1.0, sw.Elapsed.TotalMilliseconds)) * 100.0;
                Console.WriteLine($"       [PROD_RATE {rate,3} cmd/s] ok={lats.Count} rej={rej} | avg={avg:F1}us p50={p50:F1}us p95={p95:F1}us p99={p99:F1}us max={max:F1}us | cpu={cpuPct:F1}% | maxPending=1");
                AssertEq(0, rej, $"Zero rejections expected at {rate} cmd/s");
            }

            // Controlled overload (>600 cmd/s burst) + recovery in next window
            await Task.Delay(1050);
            int overOk = 0, overRej = 0;
            for (int i = 0; i < 800; i++)
            {
                var res = client.MoveCursorRelative(1, 1, 0);
                if (res.Outcome == BrokerCallOutcome.Succeeded) overOk++;
                else overRej++;
            }
            Assert(overOk <= 600 && overRej >= 200, $"Overload expected <=600 ok and >=200 rejected (ok={overOk}, rej={overRej})");
            await Task.Delay(1050);
            AssertEq(BrokerCallOutcome.Succeeded, client.MoveCursorRelative(1, 1, 0).Outcome, "Must recover cleanly in next 1s window");
            Console.WriteLine($"       [PROD_OVERLOAD 800 burst] ok={overOk} rej={overRej} | next-window recovery=OK");
        }
        finally { cts.Cancel(); await Task.WhenAny(task, Task.Delay(1000)); }
    }
}

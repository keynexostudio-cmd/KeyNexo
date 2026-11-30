using System.Windows.Forms;
using AndroidRemote.Receiver.Services;
using AndroidRemote.Receiver.UI;

namespace AndroidRemote.Receiver;

internal static class Program
{
    public const int DefaultPort = 45678;

    private const string SingleInstanceMutexName = @"Local\AndroidRemote.Receiver.SingleInstance";
    private const string ShowWindowEventName = @"Local\AndroidRemote.Receiver.ShowWindow";

    [STAThread]
    private static void Main(string[] args)
    {
        using var singleInstanceMutex = new Mutex(initiallyOwned: true, name: SingleInstanceMutexName, out bool createdNew);
        if (!createdNew)
        {
            SignalExistingInstance();
            return;
        }

        try
        {
            (int port, bool startMinimized) = WindowsStartupManager.ParseLaunchArguments(args, DefaultPort);

            ApplicationConfiguration.Initialize();

            using var showWindowEvent = new EventWaitHandle(
                initialState: false,
                mode: EventResetMode.AutoReset,
                name: ShowWindowEventName);

            using var trayContext = new TrayApplicationContext(port, showWindowEvent, startMinimized);
            Application.Run(trayContext);
        }
        finally
        {
            try
            {
                singleInstanceMutex.ReleaseMutex();
            }
            catch
            {
            }
        }
    }

    private static void SignalExistingInstance()
    {
        try
        {
            if (EventWaitHandle.TryOpenExisting(ShowWindowEventName, out EventWaitHandle? existingEvent))
            {
                using (existingEvent)
                {
                    existingEvent.Set();
                }
            }
        }
        catch
        {
        }
    }
}

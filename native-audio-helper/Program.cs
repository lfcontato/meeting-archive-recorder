using System.Text;
using NAudio.CoreAudioApi;
using NAudio.Wave;

static class Program
{
    private sealed record DeviceInfo(string Kind, string Id, string Name);

    public static int Main(string[] args)
    {
        if (args.Length == 0 || args[0].Equals("help", StringComparison.OrdinalIgnoreCase))
        {
            PrintHelp();
            return 0;
        }

        try
        {
            return args[0].ToLowerInvariant() switch
            {
                "list" => ListDevices(),
                "record-system" => Record(args, isSystem: true),
                "record-mic" => Record(args, isSystem: false),
                _ => Fail($"Comando desconhecido: {args[0]}")
            };
        }
        catch (Exception ex)
        {
            Console.Error.WriteLine(ex.Message);
            return 1;
        }
    }

    private static int ListDevices()
    {
        var enumerator = new MMDeviceEnumerator();
        foreach (var device in enumerator.EnumerateAudioEndPoints(DataFlow.Render, DeviceState.Active))
        {
            Console.WriteLine($"render\t{device.ID}\t{device.FriendlyName}");
        }

        foreach (var device in enumerator.EnumerateAudioEndPoints(DataFlow.Capture, DeviceState.Active))
        {
            Console.WriteLine($"capture\t{device.ID}\t{device.FriendlyName}");
        }

        return 0;
    }

    private static int Record(string[] args, bool isSystem)
    {
        string? deviceId = null;
        string? output = null;
        int? seconds = null;

        for (var i = 1; i < args.Length; i++)
        {
            switch (args[i].ToLowerInvariant())
            {
                case "--device-id":
                    deviceId = RequireValue(args, ref i, "--device-id");
                    break;
                case "--output":
                    output = RequireValue(args, ref i, "--output");
                    break;
                case "--seconds":
                    seconds = int.Parse(RequireValue(args, ref i, "--seconds"));
                    break;
            }
        }

        if (string.IsNullOrWhiteSpace(output))
        {
            throw new ArgumentException("Informe --output.");
        }

        Directory.CreateDirectory(Path.GetDirectoryName(output)!);
        using var writer = new WaveFileWriter(output, CaptureFormatFor(isSystem, deviceId));
        using var capture = CreateCapture(isSystem, deviceId);

        capture.DataAvailable += (_, e) =>
        {
            writer.Write(e.Buffer, 0, e.BytesRecorded);
            writer.Flush();
        };

        capture.RecordingStopped += (_, e) =>
        {
            e.Exception?.ThrowIfNotNull();
        };

        capture.StartRecording();

        using var cts = new CancellationTokenSource();
        var stopTask = Task.Run(() =>
        {
            if (seconds.HasValue)
            {
                Thread.Sleep(TimeSpan.FromSeconds(seconds.Value));
                cts.Cancel();
                return;
            }

            while (true)
            {
                var line = Console.ReadLine();
                if (line is null || line.Trim().Equals("q", StringComparison.OrdinalIgnoreCase))
                {
                    cts.Cancel();
                    return;
                }
            }
        });

        cts.Token.WaitHandle.WaitOne();
        capture.StopRecording();
        writer.Flush();
        return 0;
    }

    private static IWaveIn CreateCapture(bool isSystem, string? deviceId)
    {
        var enumerator = new MMDeviceEnumerator();
        MMDevice device;

        if (string.IsNullOrWhiteSpace(deviceId) || deviceId == "default")
        {
            device = enumerator.GetDefaultAudioEndpoint(isSystem ? DataFlow.Render : DataFlow.Capture, Role.Multimedia);
        }
        else
        {
            device = enumerator.GetDevice(deviceId);
        }

        return isSystem
            ? new WasapiLoopbackCapture(device)
            : new WasapiCapture(device);
    }

    private static WaveFormat CaptureFormatFor(bool isSystem, string? deviceId)
    {
        using var enumerator = new MMDeviceEnumerator();
        MMDevice device = string.IsNullOrWhiteSpace(deviceId) || deviceId == "default"
            ? enumerator.GetDefaultAudioEndpoint(isSystem ? DataFlow.Render : DataFlow.Capture, Role.Multimedia)
            : enumerator.GetDevice(deviceId);

        using IWaveIn capture = isSystem
            ? new WasapiLoopbackCapture(device)
            : new WasapiCapture(device);

        return capture.WaveFormat;
    }

    private static string RequireValue(string[] args, ref int index, string option)
    {
        if (index + 1 >= args.Length)
        {
            throw new ArgumentException($"Informe valor para {option}.");
        }

        index++;
        return args[index];
    }

    private static int Fail(string message)
    {
        Console.Error.WriteLine(message);
        PrintHelp();
        return 1;
    }

    private static void PrintHelp()
    {
        Console.WriteLine("NativeAudioHelper");
        Console.WriteLine("  list");
        Console.WriteLine("  record-system --output <wav> [--device-id <id>] [--seconds <n>]");
        Console.WriteLine("  record-mic --output <wav> [--device-id <id>] [--seconds <n>]");
    }

    private static void ThrowIfNotNull(this Exception? ex)
    {
        if (ex is not null)
        {
            throw ex;
        }
    }
}

using System.Text.Json;
using System.Text.Json.Serialization;
using Keyck.Protocol;

namespace Keyck.Pc.Config;

public sealed class AppConfig
{
    public string PcId { get; set; } = "";
    public string PhoneIp { get; set; } = "";
    public int Port { get; set; } = 24810;

    // Legacy M1 field (kept for graceful transition; empty once paired via TLS)
    public string PairingToken { get; set; } = "";

    // M2 permanent mutual-pinning pairing state
    public string PairedPhoneId { get; set; } = "";
    public string PairedPhoneName { get; set; } = "";
    public string PairedPhoneFingerprint { get; set; } = "";

    [JsonConverter(typeof(JsonStringEnumConverter))]
    public ScreenEdge Edge { get; set; } = ScreenEdge.Right;

    public int EdgePushThresholdPx { get; set; } = 40;
    public double MouseSpeed { get; set; } = 2.2;
    public bool MouseAccelEnabled { get; set; } = true;
    public double MouseAccelStrength { get; set; } = 0.4;
    public bool StartWithWindows { get; set; } = true;
    public bool HidePcCursorWhenRemote { get; set; } = true;
    public bool ClipboardSyncEnabled { get; set; } = true;

    [JsonIgnore]
    public bool IsPaired => !string.IsNullOrWhiteSpace(PairedPhoneFingerprint);

    private static string ConfigDir =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "Keyck");

    private static string ConfigPath => Path.Combine(ConfigDir, "config.json");

    public static AppConfig Load()
    {
        AppConfig cfg;
        try
        {
            if (File.Exists(ConfigPath))
            {
                var json = File.ReadAllText(ConfigPath);
                cfg = JsonSerializer.Deserialize<AppConfig>(json) ?? new AppConfig();
            }
            else
            {
                cfg = new AppConfig();
            }
        }
        catch
        {
            cfg = new AppConfig();
        }

        if (string.IsNullOrWhiteSpace(cfg.PcId))
        {
            cfg.PcId = Guid.NewGuid().ToString("N")[..16];
            cfg.Save();
        }
        return cfg;
    }

    public void Save()
    {
        try
        {
            Directory.CreateDirectory(ConfigDir);
            var json = JsonSerializer.Serialize(this, new JsonSerializerOptions { WriteIndented = true });
            File.WriteAllText(ConfigPath, json);
        }
        catch
        {
        }
    }

    public void ClearPairing()
    {
        PairedPhoneId = "";
        PairedPhoneName = "";
        PairedPhoneFingerprint = "";
        PairingToken = "";
        Save();
    }
}

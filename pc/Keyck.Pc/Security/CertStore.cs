using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text.Json;

namespace Keyck.Pc.Security;

/// <summary>
/// Manages the PC's permanent self-signed ECDSA P-256 certificate for mutual
/// TLS 1.3 pinning, plus single-use short-lived (2-minute) QR pairing sessions.
/// </summary>
public sealed class CertStore
{
    public const int QrLifetimeSeconds = 120;

    private static readonly string CertDir =
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "Keyck");
    private static readonly string CertPath = Path.Combine(CertDir, "pc-cert.pfx");
    private const string LocalPfxPass = "keyck-local-device-cert";

    public X509Certificate2 Certificate { get; }
    public byte[] FingerprintBytes { get; }
    public string FingerprintHex { get; }
    public string FingerprintShort => FingerprintHex[..16];

    // Single-use short-lived QR secret (invalidated immediately upon use or expiry)
    private byte[]? _qrSecret;
    private long _qrExpiresUnix;
    private readonly object _qrLock = new();

    public CertStore()
    {
        Directory.CreateDirectory(CertDir);
        Certificate = LoadOrCreateCertificate();
        FingerprintBytes = SHA256.HashData(Certificate.RawData);
        FingerprintHex = Convert.ToHexString(FingerprintBytes).ToLowerInvariant();
    }

    private static X509Certificate2 LoadOrCreateCertificate()
    {
        if (File.Exists(CertPath))
        {
            try
            {
                var loaded = new X509Certificate2(
                    CertPath,
                    LocalPfxPass,
                    X509KeyStorageFlags.Exportable | X509KeyStorageFlags.PersistKeySet | X509KeyStorageFlags.UserKeySet
                );
                if (loaded.HasPrivateKey && loaded.NotAfter > DateTime.UtcNow.AddDays(30))
                    return loaded;
            }
            catch
            {
            }
        }

        using var ecdsa = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var req = new CertificateRequest(
            $"CN=Keyck-PC-{Environment.MachineName}",
            ecdsa,
            HashAlgorithmName.SHA256
        );
        req.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, false));
        req.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature, false));
        req.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(
            new OidCollection { new("1.3.6.1.5.5.7.3.2") }, // TLS Client Auth
            false));

        using var created = req.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-1), DateTimeOffset.UtcNow.AddYears(20));
        var pfxBytes = created.Export(X509ContentType.Pfx, LocalPfxPass);
        File.WriteAllBytes(CertPath, pfxBytes);

        // Reload with UserKeySet + PersistKeySet so Windows Schannel can use the private key
        return new X509Certificate2(
            pfxBytes,
            LocalPfxPass,
            X509KeyStorageFlags.Exportable | X509KeyStorageFlags.PersistKeySet | X509KeyStorageFlags.UserKeySet
        );
    }

    public static string ComputeFingerprintHex(X509Certificate cert)
    {
        var hash = SHA256.HashData(cert.GetRawCertData());
        return Convert.ToHexString(hash).ToLowerInvariant();
    }

    public static bool FingerprintsEqual(string? a, string? b)
    {
        if (string.IsNullOrWhiteSpace(a) || string.IsNullOrWhiteSpace(b)) return false;
        return CryptographicOperations.FixedTimeEquals(
            System.Text.Encoding.ASCII.GetBytes(a.Trim().ToLowerInvariant()),
            System.Text.Encoding.ASCII.GetBytes(b.Trim().ToLowerInvariant())
        );
    }

    public (string qrJson, long expiresUnix) CreateNewQrSession(string pcId, int port)
    {
        lock (_qrLock)
        {
            _qrSecret = RandomNumberGenerator.GetBytes(16);
            _qrExpiresUnix = DateTimeOffset.UtcNow.ToUnixTimeSeconds() + QrLifetimeSeconds;
            var payload = new
            {
                v = 1,
                id = pcId,
                n = Environment.MachineName,
                fp = FingerprintHex,
                s = Convert.ToHexString(_qrSecret).ToLowerInvariant(),
                p = port,
                e = _qrExpiresUnix
            };
            return (JsonSerializer.Serialize(payload), _qrExpiresUnix);
        }
    }

    public byte[]? GetActiveQrSecret()
    {
        lock (_qrLock)
        {
            if (_qrSecret == null) return null;
            if (DateTimeOffset.UtcNow.ToUnixTimeSeconds() >= _qrExpiresUnix)
            {
                _qrSecret = null;
                return null;
            }
            return (byte[])_qrSecret.Clone();
        }
    }

    public void ConsumeQrSecret()
    {
        lock (_qrLock)
        {
            if (_qrSecret != null)
            {
                CryptographicOperations.ZeroMemory(_qrSecret);
                _qrSecret = null;
            }
            _qrExpiresUnix = 0;
        }
    }
}

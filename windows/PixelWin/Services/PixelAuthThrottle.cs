namespace PixelWin.Services;

/// <summary>
/// Per-client limit on failed bearer-token attempts from non-loopback peers: after <see cref="Limit"/>
/// failures within <see cref="WindowSeconds"/> seconds the client gets 429 until the oldest failure leaves
/// the window. Same limits as AuthFailureThrottle in mcp/pixel_mcp.py and PixelAuthThrottle in
/// macos/PixelApp/Sources/PixelAgentServer.swift.
/// </summary>
internal sealed class PixelAuthThrottle
{
    public const int Limit = 10;
    public const double WindowSeconds = 60;
    private const int MaxClients = 4096;

    private readonly object _lock = new();
    private readonly Dictionary<string, List<double>> _fails = new(StringComparer.Ordinal);
    private readonly Func<double> _clock;

    public PixelAuthThrottle(Func<double>? clock = null)
    {
        _clock = clock ?? (() => Environment.TickCount64 / 1000.0);
    }

    private List<double> Recent(string ip, double now)
    {
        if (!_fails.TryGetValue(ip, out var list)) return new List<double>();
        list.RemoveAll(t => now - t >= WindowSeconds);
        if (list.Count == 0) _fails.Remove(ip);
        return list;
    }

    /// <summary>Seconds the client must wait, or 0 when it may try again.</summary>
    public int RetryAfter(string ip)
    {
        lock (_lock)
        {
            double now = _clock();
            var recent = Recent(ip, now);
            if (recent.Count < Limit) return 0;
            return Math.Max(1, (int)Math.Ceiling(recent[^Limit] + WindowSeconds - now));
        }
    }

    public void RecordFailure(string ip)
    {
        lock (_lock)
        {
            double now = _clock();
            if (!_fails.ContainsKey(ip) && _fails.Count >= MaxClients)
            {
                foreach (string other in _fails.Keys.ToList()) Recent(other, now);
                if (_fails.Count >= MaxClients) _fails.Remove(_fails.Keys.First());
            }
            var recent = Recent(ip, now);
            recent.Add(now);
            _fails[ip] = recent;
        }
    }

    public void Reset(string ip)
    {
        lock (_lock) _fails.Remove(ip);
    }
}

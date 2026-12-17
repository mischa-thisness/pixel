package us.thisness.sovereigndeck.shizuku;

interface IShizukuShellService {
    int getUid();
    String exec(in String[] cmd, int timeoutSec);
    void destroy();
}

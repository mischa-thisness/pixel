import Foundation
import IOKit
import CoreGraphics
import Darwin

func checkLockState() -> [String: Any] {
    var ioConsoleLocked = false
    var cgsSessionLocked: Bool? = nil
    var onConsole = false
    var clamshellClosed = false

    // 1. Authoritative IORegistry root IOConsoleUsers (works from both root LaunchDaemon and Aqua LaunchAgent!)
    let root = IORegistryGetRootEntry(kIOMainPortDefault)
    if root != 0 {
        if let usersRef = IORegistryEntryCreateCFProperty(root, "IOConsoleUsers" as CFString, kCFAllocatorDefault, 0)?.takeRetainedValue() as? [[String: Any]] {
            for u in usersRef {
                if let onC = u["kCGSSessionOnConsoleKey"] as? Bool, onC {
                    onConsole = true
                    if let locked = u["CGSSessionScreenIsLocked"] as? Bool {
                        cgsSessionLocked = locked
                        if locked { ioConsoleLocked = true }
                    }
                }
            }
        }
        if let topLocked = IORegistryEntryCreateCFProperty(root, "IOConsoleLocked" as CFString, kCFAllocatorDefault, 0)?.takeRetainedValue() as? Bool, topLocked {
            ioConsoleLocked = true
        }
        IOObjectRelease(root)
    }

    // 2. Clamshell check (AppleClamshellState)
    let matching = IOServiceMatching("IOPMrootDomain")
    let rootDomain = IOServiceGetMatchingService(kIOMainPortDefault, matching)
    if rootDomain != 0 {
        if let c = IORegistryEntryCreateCFProperty(rootDomain, "AppleClamshellState" as CFString, kCFAllocatorDefault, 0)?.takeRetainedValue() as? Bool {
            clamshellClosed = c
        }
        IOObjectRelease(rootDomain)
    }

    // 3. CGSessionCopyCurrentDictionary fallback (when running in Aqua session)
    if cgsSessionLocked == nil, let dict = CGSessionCopyCurrentDictionary() as? [String: Any] {
        if let locked = dict["CGSSessionScreenIsLocked"] as? Bool {
            cgsSessionLocked = locked
            if locked { ioConsoleLocked = true }
        }
    }

    let activeDisplays = CGDisplayCount(8)
    var displayIDs = [CGDirectDisplayID](repeating: 0, count: Int(activeDisplays))
    var displayCount: CGDisplayCount = 0
    CGGetActiveDisplayList(activeDisplays, &displayIDs, &displayCount)

    return [
        "locked": ioConsoleLocked,
        "cgs_session_screen_is_locked": cgsSessionLocked as Any,
        "on_console": onConsole,
        "clamshell_closed": clamshellClosed,
        "active_displays": Int(displayCount)
    ]
}

func lockNow() {
    guard let handle = dlopen("/System/Library/PrivateFrameworks/login.framework/Versions/Current/login", RTLD_LAZY) else {
        fputs("Failed to dlopen login.framework\n", stderr)
        exit(1)
    }
    defer { dlclose(handle) }
    guard let sym = dlsym(handle, "SACLockScreenImmediate") else {
        fputs("Failed to resolve SACLockScreenImmediate\n", stderr)
        exit(1)
    }
    typealias LockFn = @convention(c) () -> Void
    let fn = unsafeBitCast(sym, to: LockFn.self)
    fn()
}

let args = CommandLine.arguments
if args.contains("--lock-now") {
    lockNow()
    print("{\"locked_triggered\": true}")
} else {
    let data = try JSONSerialization.data(withJSONObject: checkLockState(), options: [.prettyPrinted])
    print(String(data: data, encoding: .utf8)!)
}

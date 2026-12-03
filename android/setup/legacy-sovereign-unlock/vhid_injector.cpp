// vhid_injector.cpp — Zero-Dependency Native ARM64 Karabiner-DriverKit-VirtualHIDDevice v8.8.0 (Protocol v7) Injector
// Reads password strictly from stdin (NEVER argv), locks RAM with mlock(), wipes with memset_s(),
// verifies IOKit IOConsoleLocked == true BEFORE waking, BEFORE typing, and BEFORE Return (zero blind-typing leak!).
// Exit codes: 0 typed + Return, 10 not locked, 11 no stdin, 12-14 virtual HID unavailable,
//   15/16 unlocked during typing, 17 non-ASCII character, 18 login layout not US/ABC (override:
//   SOVEREIGN_UNLOCK_ALLOW_ANY_LAYOUT=1), 19 password typed but screen unlocked before Return.
// Build: clang++ -std=c++20 -O2 -framework IOKit -framework CoreFoundation vhid_injector.cpp -o bin/vhid_injector

#define __STDC_WANT_LIB_EXT1__ 1
#include <CoreFoundation/CoreFoundation.h>
#include <IOKit/IOKitLib.h>
#include <IOKit/pwr_mgt/IOPMLib.h>
#include <arpa/inet.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#include <chrono>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <iostream>
#include <string>
#include <thread>
#include <vector>

namespace {

constexpr const char* kVhidSocketPath =
    "/Library/Application Support/org.pqrs/tmp/rootonly/karabiner_virtual_hid_device_service.sock";
constexpr uint16_t kClientProtocolVersion = 7;
constexpr uint8_t kMsgTypeRequest = 4;
constexpr uint8_t kMsgTypeResponse = 5;
constexpr uint8_t kReqKeyboardInit = 0;
constexpr uint8_t kReqKeyboardTerminate = 1;
constexpr uint8_t kReqPostKeyboardReport = 6;
constexpr uint8_t kRespKeyboardReady = 4;

constexpr uint8_t kModLeftShift = 0x02;
constexpr uint8_t kModLeftCommand = 0x08;
constexpr uint16_t kKeyReturn = 0x28;
constexpr uint16_t kKeyBackspace = 0x2A;
constexpr uint16_t kKeyA = 0x04;
constexpr uint16_t kKeyLeftShiftUsage = 0xE1;

struct __attribute__((packed)) KeyboardParams {
  uint64_t vendor_id;
  uint64_t product_id;
  uint64_t country_code;
};

struct __attribute__((packed)) KeyboardReport {
  uint8_t report_id;
  uint8_t modifiers;
  uint8_t reserved;
  uint16_t keys[32];
};

bool isConsoleLocked() {
  io_registry_entry_t root = IORegistryGetRootEntry(kIOMainPortDefault);
  if (!root) return false;
  bool locked = false;

  CFTypeRef topLocked = IORegistryEntryCreateCFProperty(root, CFSTR("IOConsoleLocked"), kCFAllocatorDefault, 0);
  if (topLocked) {
    if (CFGetTypeID(topLocked) == CFBooleanGetTypeID() && CFBooleanGetValue(static_cast<CFBooleanRef>(topLocked))) {
      locked = true;
    }
    CFRelease(topLocked);
  }

  if (!locked) {
    CFTypeRef users = IORegistryEntryCreateCFProperty(root, CFSTR("IOConsoleUsers"), kCFAllocatorDefault, 0);
    if (users && CFGetTypeID(users) == CFArrayGetTypeID()) {
      CFArrayRef arr = static_cast<CFArrayRef>(users);
      CFIndex count = CFArrayGetCount(arr);
      for (CFIndex i = 0; i < count; ++i) {
        CFTypeRef item = CFArrayGetValueAtIndex(arr, i);
        if (item && CFGetTypeID(item) == CFDictionaryGetTypeID()) {
          CFDictionaryRef dict = static_cast<CFDictionaryRef>(item);
          CFTypeRef onC = CFDictionaryGetValue(dict, CFSTR("kCGSSessionOnConsoleKey"));
          CFTypeRef scrL = CFDictionaryGetValue(dict, CFSTR("CGSSessionScreenIsLocked"));
          if (onC && CFGetTypeID(onC) == CFBooleanGetTypeID() && CFBooleanGetValue(static_cast<CFBooleanRef>(onC)) &&
              scrL && CFGetTypeID(scrL) == CFBooleanGetTypeID() && CFBooleanGetValue(static_cast<CFBooleanRef>(scrL))) {
            locked = true;
          }
        }
      }
    }
    if (users) CFRelease(users);
  }

  IOObjectRelease(root);
  return locked;
}

void wakeDisplay() {
  IOPMAssertionID assertionID = 0;
  IOPMAssertionDeclareUserActivity(CFSTR("MacSovereignUnlockWake"), kIOPMUserActiveLocal, &assertionID);
  if (assertionID != 0) {
    IOPMAssertionRelease(assertionID);
  }
}

bool writeAll(int fd, const uint8_t* buf, size_t len) {
  size_t written = 0;
  while (written < len) {
    ssize_t n = send(fd, buf + written, len - written, 0);
    if (n <= 0) return false;
    written += static_cast<size_t>(n);
  }
  return true;
}

bool readAll(int fd, uint8_t* buf, size_t len) {
  size_t got = 0;
  while (got < len) {
    ssize_t n = recv(fd, buf + got, len - got, 0);
    if (n <= 0) return false;
    got += static_cast<size_t>(n);
  }
  return true;
}

bool sendFrame(int fd, uint64_t req_id, uint8_t req_type, const void* body, size_t body_len) {
  std::vector<uint8_t> payload;
  payload.resize(sizeof(uint16_t) + sizeof(uint8_t) + body_len);
  std::memcpy(payload.data(), &kClientProtocolVersion, sizeof(uint16_t));
  payload[2] = req_type;
  if (body && body_len > 0) {
    std::memcpy(payload.data() + 3, body, body_len);
  }

  uint32_t wire_body_size = static_cast<uint32_t>(1 + 8 + payload.size());
  std::vector<uint8_t> frame;
  frame.reserve(4 + wire_body_size);
  frame.push_back((wire_body_size >> 24) & 0xff);
  frame.push_back((wire_body_size >> 16) & 0xff);
  frame.push_back((wire_body_size >> 8) & 0xff);
  frame.push_back(wire_body_size & 0xff);
  frame.push_back(kMsgTypeRequest);
  for (int i = 7; i >= 0; --i) {
    frame.push_back((req_id >> (i * 8)) & 0xff);
  }
  frame.insert(frame.end(), payload.begin(), payload.end());
  return writeAll(fd, frame.data(), frame.size());
}

bool waitForKeyboardReady(int fd, int timeout_ms) {
  auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeout_ms);
  struct timeval tv { .tv_sec = 0, .tv_usec = 200000 };
  setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));

  while (std::chrono::steady_clock::now() < deadline) {
    uint8_t hdr[4];
    if (!readAll(fd, hdr, 4)) continue;
    uint32_t bsz = (uint32_t(hdr[0]) << 24) | (uint32_t(hdr[1]) << 16) | (uint32_t(hdr[2]) << 8) | uint32_t(hdr[3]);
    if (bsz == 0 || bsz > 4096) return false;
    std::vector<uint8_t> msg(bsz);
    if (!readAll(fd, msg.data(), bsz)) return false;
    uint8_t mtype = msg[0];
    if ((mtype == kMsgTypeRequest || mtype == kMsgTypeResponse) && bsz >= 9) {
      // If server sent a status request, ACK with empty response
      if (mtype == kMsgTypeRequest) {
        uint8_t ack[13];
        uint32_t ack_sz = 9;
        ack[0] = (ack_sz >> 24) & 0xff;
        ack[1] = (ack_sz >> 16) & 0xff;
        ack[2] = (ack_sz >> 8) & 0xff;
        ack[3] = ack_sz & 0xff;
        ack[4] = kMsgTypeResponse;
        std::memcpy(ack + 5, msg.data() + 1, 8);
        writeAll(fd, ack, sizeof(ack));
      }
      for (size_t i = 9; i + 1 < bsz; i += 2) {
        if (msg[i] == kRespKeyboardReady && msg[i + 1] != 0) {
          return true;
        }
      }
    }
  }
  return false;
}

// asciiToHid() emits US-ANSI usages, so the password is only typed correctly when the login window
// uses a US-equivalent layout. Anything else would type a wrong password and burn login attempts.
std::string loginKeyboardLayout() {
  // /Library/Preferences/com.apple.HIToolbox.plist: the layout loginwindow uses.
  CFPropertyListRef v = CFPreferencesCopyValue(CFSTR("AppleCurrentKeyboardLayoutInputSourceID"),
                                               CFSTR("com.apple.HIToolbox"), kCFPreferencesAnyUser,
                                               kCFPreferencesAnyHost);
  if (!v) return "";
  std::string out;
  if (CFGetTypeID(v) == CFStringGetTypeID()) {
    char buf[256];
    if (CFStringGetCString(static_cast<CFStringRef>(v), buf, sizeof(buf), kCFStringEncodingUTF8)) {
      out = buf;
    }
  }
  CFRelease(v);
  return out;
}

bool layoutSupported(const std::string& id) {
  if (id.empty()) return true;  // never changed from the macOS default (US / ABC)
  if (id == "com.apple.keylayout.US" || id == "com.apple.keylayout.ABC") return true;
  // Opt-in for users whose password only uses keys at the same position on their layout.
  const char* any = getenv("SOVEREIGN_UNLOCK_ALLOW_ANY_LAYOUT");
  return any != nullptr && std::string(any) == "1";
}

bool asciiToHid(char c, uint8_t& mod, uint16_t& code) {
  mod = 0;
  code = 0;
  if (c >= 'a' && c <= 'z') { code = static_cast<uint16_t>(0x04 + (c - 'a')); return true; }
  if (c >= 'A' && c <= 'Z') { mod = kModLeftShift; code = static_cast<uint16_t>(0x04 + (c - 'A')); return true; }
  if (c >= '1' && c <= '9') { code = static_cast<uint16_t>(0x1E + (c - '1')); return true; }
  if (c == '0') { code = 0x27; return true; }
  switch (c) {
    case ' ': code = 0x2C; return true;
    case '-': code = 0x2D; return true;
    case '=': code = 0x2E; return true;
    case '[': code = 0x2F; return true;
    case ']': code = 0x30; return true;
    case '\\': code = 0x31; return true;
    case ';': code = 0x33; return true;
    case '\'': code = 0x34; return true;
    case '`': code = 0x35; return true;
    case ',': code = 0x36; return true;
    case '.': code = 0x37; return true;
    case '/': code = 0x38; return true;
    case '!': mod = kModLeftShift; code = 0x1E; return true;
    case '@': mod = kModLeftShift; code = 0x1F; return true;
    case '#': mod = kModLeftShift; code = 0x20; return true;
    case '$': mod = kModLeftShift; code = 0x21; return true;
    case '%': mod = kModLeftShift; code = 0x22; return true;
    case '^': mod = kModLeftShift; code = 0x23; return true;
    case '&': mod = kModLeftShift; code = 0x24; return true;
    case '*': mod = kModLeftShift; code = 0x25; return true;
    case '(': mod = kModLeftShift; code = 0x26; return true;
    case ')': mod = kModLeftShift; code = 0x27; return true;
    case '_': mod = kModLeftShift; code = 0x2D; return true;
    case '+': mod = kModLeftShift; code = 0x2E; return true;
    case '{': mod = kModLeftShift; code = 0x2F; return true;
    case '}': mod = kModLeftShift; code = 0x30; return true;
    case '|': mod = kModLeftShift; code = 0x31; return true;
    case ':': mod = kModLeftShift; code = 0x33; return true;
    case '"': mod = kModLeftShift; code = 0x34; return true;
    case '~': mod = kModLeftShift; code = 0x35; return true;
    case '<': mod = kModLeftShift; code = 0x36; return true;
    case '>': mod = kModLeftShift; code = 0x37; return true;
    case '?': mod = kModLeftShift; code = 0x38; return true;
    default: return false;
  }
}

void tapKey(int fd, uint64_t& seq, uint8_t mod, uint16_t code, int hold_ms = 18, int gap_ms = 22) {
  KeyboardReport down{};
  down.report_id = 1;
  down.modifiers = mod;
  down.keys[0] = code;
  sendFrame(fd, ++seq, kReqPostKeyboardReport, &down, sizeof(down));
  std::this_thread::sleep_for(std::chrono::milliseconds(hold_ms));

  KeyboardReport up{};
  up.report_id = 1;
  sendFrame(fd, ++seq, kReqPostKeyboardReport, &up, sizeof(up));
  std::this_thread::sleep_for(std::chrono::milliseconds(gap_ms));
}

}  // namespace

int main(int argc, char** argv) {
  if (argc > 1 && std::string(argv[1]) == "--check-lock") {
    std::cout << (isConsoleLocked() ? "LOCKED" : "UNLOCKED") << std::endl;
    return isConsoleLocked() ? 0 : 2;
  }
  if (argc > 1 && std::string(argv[1]) == "--check-layout") {
    const std::string id = loginKeyboardLayout();
    const bool ok = layoutSupported(id);
    std::cout << (id.empty() ? "(default)" : id) << (ok ? " SUPPORTED" : " UNSUPPORTED") << std::endl;
    return ok ? 0 : 18;
  }

  // Strictly require screen lock BEFORE even touching stdin or socket!
  if (!isConsoleLocked()) {
    std::cerr << "ABORT: Screen is NOT locked (IOConsoleLocked == false). Refusing to inject keys." << std::endl;
    return 10;
  }

  const std::string layout = loginKeyboardLayout();
  if (!layoutSupported(layout)) {
    std::cerr << "ABORT: Login keyboard layout " << layout
              << " is not US/ABC; the US key map would type a wrong password. Zero keys sent." << std::endl;
    return 18;
  }

  std::string secret;
  if (!std::getline(std::cin, secret) || secret.empty()) {
    std::cerr << "ABORT: No password provided on stdin." << std::endl;
    return 11;
  }
  mlock(secret.data(), secret.size());

  auto wipe = [&]() {
    memset_s(secret.data(), secret.size(), 0, secret.size());
    munlock(secret.data(), secret.size());
  };

  int fd = socket(AF_UNIX, SOCK_STREAM, 0);
  if (fd < 0) {
    wipe();
    std::cerr << "ABORT: socket() failed" << std::endl;
    return 12;
  }

  sockaddr_un addr{};
  addr.sun_family = AF_UNIX;
  std::strncpy(addr.sun_path, kVhidSocketPath, sizeof(addr.sun_path) - 1);
  if (connect(fd, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) != 0) {
    close(fd);
    wipe();
    std::cerr << "ABORT: Cannot connect to Karabiner-VirtualHIDDevice-Daemon socket (needs uid 0 & activated dext)." << std::endl;
    return 13;
  }

  uint64_t seq = 1;
  KeyboardParams params{0x16c0, 0x27db, 33 /* US */};
  sendFrame(fd, ++seq, kReqKeyboardInit, &params, sizeof(params));
  if (!waitForKeyboardReady(fd, 4000)) {
    close(fd);
    wipe();
    std::cerr << "ABORT: Virtual HID keyboard did not become ready within 4s (approve Driver Extension in System Settings)." << std::endl;
    return 14;
  }

  // Wake display and allow loginwindow focus to settle, then RE-VERIFY lock state
  wakeDisplay();
  tapKey(fd, seq, 0, kKeyLeftShiftUsage, 15, 25);
  std::this_thread::sleep_for(std::chrono::milliseconds(550));

  if (!isConsoleLocked()) {
    sendFrame(fd, ++seq, kReqKeyboardTerminate, nullptr, 0);
    close(fd);
    wipe();
    std::cerr << "ABORT: Screen unlocked during wake settle (Touch ID?). Zero password keys sent." << std::endl;
    return 15;
  }

  // Clear any stray wake characters
  tapKey(fd, seq, kModLeftCommand, kKeyA);
  tapKey(fd, seq, 0, kKeyBackspace);

  // Inject scancodes with mid-stream lock check
  for (size_t i = 0; i < secret.size(); ++i) {
    if (i % 6 == 0 && !isConsoleLocked()) {
      sendFrame(fd, ++seq, kReqKeyboardTerminate, nullptr, 0);
      close(fd);
      wipe();
      std::cerr << "ABORT: Lock state flipped mid-stream; halted immediately." << std::endl;
      return 16;
    }
    uint8_t mod = 0;
    uint16_t code = 0;
    if (!asciiToHid(secret[i], mod, code)) {
      sendFrame(fd, ++seq, kReqKeyboardTerminate, nullptr, 0);
      close(fd);
      wipe();
      std::cerr << "ABORT: Unsupported non-ASCII password character." << std::endl;
      return 17;
    }
    tapKey(fd, seq, mod, code);
  }

  // Final lock-state verification before Return
  bool returnSent = false;
  if (isConsoleLocked()) {
    tapKey(fd, seq, 0, kKeyReturn);
    returnSent = true;
  }

  std::this_thread::sleep_for(std::chrono::milliseconds(150));
  sendFrame(fd, ++seq, kReqKeyboardTerminate, nullptr, 0);
  close(fd);
  wipe();
  if (!returnSent) {
    std::cerr << "ABORT: Screen unlocked before Return; password typed but Return NOT sent." << std::endl;
    return 19;
  }
  std::cout << "OK: Unlock sequence injected via Karabiner DriverKit VirtualHIDDevice." << std::endl;
  return 0;
}

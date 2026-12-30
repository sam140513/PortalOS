// SPDX-License-Identifier: GPL-3.0-or-later

// Host unit test for the clean-room software PIN-only AppleKeyStore passcode state machine
// (kernel/aks_passcode.h): default no-passcode parity, setting/persisting/reloading a PIN,
// wrong/right verification, locking/unlocking, failed attempt counting, clearing, malformed
// disk record rejection, and DER "sls" encoding.
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <string>
#include <unistd.h>

#include "../../kernel/aks_passcode.h"

static int failures;

static void check(bool ok, const char* what) {
  printf("%s %s\n", ok ? "ok" : "FAIL", what);
  if (!ok) ++failures;
}

static bool test_rng(uint8_t* dst, size_t len) {
  for (size_t i = 0; i < len; ++i) dst[i] = static_cast<uint8_t>(0x5a + i);
  return true;
}

int main() {
  using namespace idroid::aks::passcode;
  const char* tmp_env = std::getenv("TMPDIR");
  const std::string base = (tmp_env && *tmp_env) ? std::string(tmp_env) : std::string(".");
  const std::string dir = base + "/idroid-akspasscode-test-" + std::to_string(getpid());
  std::filesystem::create_directories(dir);
  const std::string path = dir + "/aks.passcode";

  // 1. Default (no file): matches stock iDroid (2 | 4, sls = 3)
  State st{};
  check(st.init_from_disk(path) == LoadStatus::kNotFound, "no file returns kNotFound");
  check(st.lock_state_bits() == (kLockBitNoPasscode | kLockBitUnlockedSinceBoot), "default bits 2|4");
  check(st.device_state_sls() == kSlsDisabled, "default sls == 3 (disabled)");
  uint8_t der[12]{};
  check(st.encode_device_state_der(der) == 12 && der[11] == 3, "DER sls == 3");

  // 2. Reject too-short PIN
  const uint8_t short_pin[] = {'1', '2', '3'};
  check(!st.set_passcode(short_pin, sizeof short_pin, path, 256, test_rng), "rejects 3-digit PIN");

  // 3. Set 4-digit PIN and verify unlocked state
  const uint8_t pin4[] = {'2', '5', '8', '0'};
  check(st.set_passcode(pin4, sizeof pin4, path, 256, test_rng), "sets 4-digit PIN");
  check(st.lock_state_bits() == kLockBitUnlockedSinceBoot, "set leaves unlocked since boot (4)");
  check(st.device_state_sls() == kSlsUnlocked, "set sls == 0 (unlocked)");
  check(std::filesystem::exists(path), "aks.passcode persisted");

  // 4. Reload from disk: starts locked until unlocked
  State reloaded{};
  check(reloaded.init_from_disk(path) == LoadStatus::kOk, "reloads aks.passcode");
  check(reloaded.lock_state_bits() == kLockBitLocked, "reloaded starts locked (1)");
  check(reloaded.device_state_sls() == kSlsLocked, "reloaded sls == 1 (locked)");

  // 5. Wrong PIN fails and increments counter
  const uint8_t wrong[] = {'9', '9', '9', '9'};
  check(!reloaded.unlock(wrong, sizeof wrong), "wrong PIN refused");
  check(reloaded.failed_attempts == 1, "failed_attempts == 1");
  check(reloaded.device_state_sls() == kSlsLocked, "stays locked after wrong PIN");

  // 6. Correct PIN unlocks and resets failed counter
  check(reloaded.unlock(pin4, sizeof pin4), "correct PIN unlocks");
  check(reloaded.failed_attempts == 0, "failed_attempts reset to 0");
  check(reloaded.lock_state_bits() == kLockBitUnlockedSinceBoot, "unlocked bits == 4");
  check(reloaded.device_state_sls() == kSlsUnlocked, "unlocked sls == 0");

  // 7. Explicit lock re-locks while preserving unlocked_since_boot
  reloaded.lock();
  check(reloaded.lock_state_bits() == (kLockBitLocked | kLockBitUnlockedSinceBoot), "relocked bits == 1|4");
  check(reloaded.device_state_sls() == kSlsLocked, "relocked sls == 1");
  check(reloaded.unlock(pin4, sizeof pin4), "re-unlock with 4-digit PIN");

  // 8. Clear passcode restores stock defaults and deletes file
  check(reloaded.clear_passcode(path), "clears passcode");
  check(!std::filesystem::exists(path), "aks.passcode deleted");
  check(reloaded.lock_state_bits() == (kLockBitNoPasscode | kLockBitUnlockedSinceBoot), "cleared bits 2|4");
  check(reloaded.device_state_sls() == kSlsDisabled, "cleared sls == 3");

  // 9. Malformed file safely falls back to no-passcode
  {
    std::ofstream bad(path, std::ios::binary);
    bad << "BAD!";
  }
  State bad_st{};
  check(bad_st.init_from_disk(path) == LoadStatus::kMalformed, "malformed file detected");
  check(bad_st.device_state_sls() == kSlsDisabled, "malformed file safe fallback sls == 3");

  // 10. 6-digit PIN round trip
  const uint8_t pin6[] = {'1', '3', '5', '7', '9', '0'};
  check(bad_st.set_passcode(pin6, sizeof pin6, path, 256, test_rng), "sets 6-digit PIN");
  bad_st.lock();
  check(!bad_st.unlock(pin4, sizeof pin4), "old 4-digit PIN rejected");
  check(bad_st.unlock(pin6, sizeof pin6), "6-digit PIN unlocks");

  std::filesystem::remove_all(dir);
  printf("%d failures\n", failures);
  return failures ? 1 : 0;
}

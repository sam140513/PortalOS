// SPDX-License-Identifier: GPL-3.0-or-later

// Clean-room software-backed PIN-only AppleKeyStore passcode state machine.
//
// Stores a salted PBKDF2-HMAC-SHA512 verifier outside the guest rootfs at
// <root_parent>/aks.passcode (mode 0600, or <scratch>/aks.passcode for --scratch runs).
// When no aks.passcode file is present, lock_state_bits() and device_state_sls() return
// the exact stock iDroid values (2 | 4 = no passcode / unlocked since boot, sls = 3 = disabled)
// so existing installations are completely unaffected and never unexpectedly locked out.
// Deleting aks.passcode immediately resets the passcode state.
//
// NOTE: This is software-only PIN state inside ikernel. It does NOT provide hardware
// Secure Enclave (SEP) isolation or TrueDepth Face ID biometrics.
#pragma once

#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "aks.h"
#include "aks_crypto.h"

namespace idroid::aks::passcode {

constexpr uint32_t kMagic = 0x4b504449u;  // 'IDPK'
constexpr uint32_t kVersion = 1u;
constexpr size_t kSaltSize = 16;
constexpr size_t kVerifierSize = 32;
constexpr uint32_t kDefaultIterations = 50000u;
constexpr size_t kMaxPasscodeLen = 64;
constexpr size_t kMinPasscodeLen = 4;
constexpr size_t kFileSize = 4 + 4 + 4 + kSaltSize + kVerifierSize;  // 60 bytes

// AppleKeyStore selector 7 lock-state bits (matches kernel/iokit.cpp).
constexpr uint64_t kLockBitLocked = 1u;
constexpr uint64_t kLockBitNoPasscode = 2u;
constexpr uint64_t kLockBitUnlockedSinceBoot = 4u;

// MobileKeyBag "sls" device lock states (matches kernel/iokit.cpp selector 17/35).
constexpr uint8_t kSlsUnlocked = 0;
constexpr uint8_t kSlsLocked = 1;
constexpr uint8_t kSlsDisabled = 3;

struct DiskRecord {
  uint32_t magic;
  uint32_t version;
  uint32_t iterations;
  uint8_t salt[kSaltSize];
  uint8_t verifier[kVerifierSize];
};

inline void encode_record(const DiskRecord& r, uint8_t out[kFileSize]) {
  crypto::store_le32(out + 0, r.magic);
  crypto::store_le32(out + 4, r.version);
  crypto::store_le32(out + 8, r.iterations);
  memcpy(out + 12, r.salt, kSaltSize);
  memcpy(out + 12 + kSaltSize, r.verifier, kVerifierSize);
}

inline bool decode_record(const uint8_t in[kFileSize], DiskRecord& r) {
  r.magic = crypto::load_le32(in + 0);
  r.version = crypto::load_le32(in + 4);
  r.iterations = crypto::load_le32(in + 8);
  if (r.magic != kMagic || r.version != kVersion || r.iterations < 1 || r.iterations > 2000000u)
    return false;
  memcpy(r.salt, in + 12, kSaltSize);
  memcpy(r.verifier, in + 12 + kSaltSize, kVerifierSize);
  return true;
}

inline std::string store_path(const char* root_path, const char* scratch_dir) {
  if (scratch_dir && *scratch_dir) {
    std::string d(scratch_dir);
    while (d.size() > 1 && d.back() == '/') d.pop_back();
    return d + "/aks.passcode";
  }
  const std::string parent = key_store::parent_dir_of(root_path);
  return parent.empty() ? std::string() : (parent + "/aks.passcode");
}

inline bool save_file_atomic(const std::string& path, const DiskRecord& rec) {
  if (path.empty()) return false;
  uint8_t buf[kFileSize];
  encode_record(rec, buf);
  std::string tmpl = path + ".tmp.XXXXXX";
  std::vector<char> tmp(tmpl.begin(), tmpl.end());
  tmp.push_back('\0');
  int fd = mkstemp(tmp.data());
  if (fd < 0) {
    crypto::secure_zero(buf, sizeof buf);
    return false;
  }
  (void)fchmod(fd, 0600);
  size_t done = 0;
  bool ok = true;
  while (done < sizeof buf) {
    ssize_t n = write(fd, buf + done, sizeof buf - done);
    if (n < 0) {
      if (errno == EINTR) continue;
      ok = false;
      break;
    }
    done += static_cast<size_t>(n);
  }
  crypto::secure_zero(buf, sizeof buf);
  if (ok && fsync(fd) != 0) ok = false;
  if (close(fd) != 0) ok = false;
  if (!ok || rename(tmp.data(), path.c_str()) != 0) {
    unlink(tmp.data());
    return false;
  }
  key_store::fsync_dir(key_store::parent_dir_of(path.c_str()));
  return true;
}

enum class LoadStatus { kNotFound, kOk, kMalformed, kIoError };

inline LoadStatus load_file(const std::string& path, DiskRecord& out) {
  if (path.empty()) return LoadStatus::kNotFound;
  int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
  if (fd < 0) return errno == ENOENT ? LoadStatus::kNotFound : LoadStatus::kIoError;
  uint8_t buf[kFileSize + 1];
  size_t total = 0;
  for (;;) {
    ssize_t n = read(fd, buf + total, sizeof buf - total);
    if (n > 0) {
      total += static_cast<size_t>(n);
      if (total > kFileSize) {
        close(fd);
        crypto::secure_zero(buf, sizeof buf);
        return LoadStatus::kMalformed;
      }
      continue;
    }
    if (n == 0) break;
    if (errno == EINTR) continue;
    close(fd);
    crypto::secure_zero(buf, sizeof buf);
    return LoadStatus::kIoError;
  }
  close(fd);
  const bool ok = (total == kFileSize) && decode_record(buf, out);
  crypto::secure_zero(buf, sizeof buf);
  return ok ? LoadStatus::kOk : LoadStatus::kMalformed;
}

inline bool clear_file(const std::string& path) {
  if (path.empty()) return false;
  if (unlink(path.c_str()) == 0) return true;
  return errno == ENOENT;
}

inline bool valid_secret(const uint8_t* secret, size_t len) {
  return secret && len >= kMinPasscodeLen && len <= kMaxPasscodeLen;
}

// Shared-memory friendly software passcode state machine (POD, no pointers or heap fields).
struct State {
  uint8_t has_passcode = 0;
  uint8_t locked = 0;
  uint8_t unlocked_since_boot = 1;
  uint8_t reserved = 0;
  uint32_t iterations = kDefaultIterations;
  uint32_t failed_attempts = 0;
  uint32_t generation = 0;
  uint8_t salt[kSaltSize]{};
  uint8_t verifier[kVerifierSize]{};

  void reset_no_passcode() {
    has_passcode = 0;
    locked = 0;
    unlocked_since_boot = 1;
    failed_attempts = 0;
    ++generation;
    crypto::secure_zero(salt, sizeof salt);
    crypto::secure_zero(verifier, sizeof verifier);
  }

  LoadStatus init_from_disk(const std::string& path) {
    DiskRecord rec{};
    LoadStatus st = load_file(path, rec);
    if (st == LoadStatus::kOk) {
      has_passcode = 1;
      locked = 1;
      unlocked_since_boot = 0;
      iterations = rec.iterations;
      failed_attempts = 0;
      ++generation;
      memcpy(salt, rec.salt, kSaltSize);
      memcpy(verifier, rec.verifier, kVerifierSize);
      crypto::secure_zero(&rec, sizeof rec);
      return LoadStatus::kOk;
    }
    reset_no_passcode();
    return st;
  }

  bool set_passcode(const uint8_t* secret, size_t len, const std::string& path,
                    uint32_t iters = kDefaultIterations, RandomFn rng = default_random) {
    if (!valid_secret(secret, len) || iters < 1) return false;
    DiskRecord rec{};
    rec.magic = kMagic;
    rec.version = kVersion;
    rec.iterations = iters;
    if (!rng(rec.salt, kSaltSize)) return false;
    crypto::pbkdf2_sha512(secret, len, rec.salt, kSaltSize, iters, rec.verifier, kVerifierSize);
    if (!path.empty() && !save_file_atomic(path, rec)) {
      crypto::secure_zero(&rec, sizeof rec);
      return false;
    }
    has_passcode = 1;
    locked = 0;
    unlocked_since_boot = 1;
    iterations = iters;
    failed_attempts = 0;
    ++generation;
    memcpy(salt, rec.salt, kSaltSize);
    memcpy(verifier, rec.verifier, kVerifierSize);
    crypto::secure_zero(&rec, sizeof rec);
    return true;
  }

  bool clear_passcode(const std::string& path) {
    if (!path.empty() && !clear_file(path)) return false;
    reset_no_passcode();
    return true;
  }

  bool verify_secret(const uint8_t* secret, size_t len) const {
    if (!has_passcode) return true;
    if (!valid_secret(secret, len)) return false;
    uint8_t candidate[kVerifierSize];
    crypto::pbkdf2_sha512(secret, len, salt, kSaltSize, iterations, candidate, kVerifierSize);
    const bool match = crypto::ct_memeq(candidate, verifier, kVerifierSize);
    crypto::secure_zero(candidate, sizeof candidate);
    return match;
  }

  void lock() {
    if (!has_passcode) return;
    if (!locked) {
      locked = 1;
      ++generation;
    }
  }

  bool unlock(const uint8_t* secret, size_t len) {
    if (!has_passcode) {
      locked = 0;
      unlocked_since_boot = 1;
      return true;
    }
    if (!verify_secret(secret, len)) {
      ++failed_attempts;
      return false;
    }
    locked = 0;
    unlocked_since_boot = 1;
    failed_attempts = 0;
    ++generation;
    return true;
  }

  uint64_t lock_state_bits() const {
    if (!has_passcode) return kLockBitNoPasscode | kLockBitUnlockedSinceBoot;
    uint64_t bits = 0;
    if (locked) bits |= kLockBitLocked;
    if (unlocked_since_boot) bits |= kLockBitUnlockedSinceBoot;
    return bits;
  }

  uint8_t device_state_sls() const {
    if (!has_passcode) return kSlsDisabled;
    return locked ? kSlsLocked : kSlsUnlocked;
  }

  // Encodes the DER SET { SEQUENCE { UTF8 "sls", INTEGER state } } reply expected by
  // SpringBoard's MobileKeyBag (AppleKeyStore selectors 17 and 35).
  size_t encode_device_state_der(uint8_t out[12]) const {
    const uint8_t der[12] = {0x31, 10, 0x30, 8, 0x0c, 3, 's', 'l', 's', 0x02, 1, device_state_sls()};
    memcpy(out, der, sizeof der);
    return sizeof der;
  }
};

}  // namespace idroid::aks::passcode

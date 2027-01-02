// SPDX-License-Identifier: GPL-3.0-or-later

#include "isa_compat.h"

#include <asm/sigcontext.h>
#include <sys/auxv.h>
#include <sys/random.h>
#include <sys/uio.h>
#include <unistd.h>

#include <array>
#include <atomic>
#include <bit>
#include <cfenv>
#include <cmath>
#include <cerrno>
#include <cstdint>
#include <cstring>
#include <limits>
#include <new>

#include "loader.h"
#include "lock.h"
#include "log.h"
#include "pacga.h"
#include "plain_forms.h"
#include "signals.h"
#include "trap.h"
#include "vm.h"

namespace idroid::isa_compat {
namespace {

bool g_jscvt, g_address_pac, g_generic_pac, g_rcpc, g_rcpc2, g_sha3, g_sha512, g_dit, g_sb, g_frintts, g_lse, g_crc32, g_flagm, g_fphp;
std::atomic<bool> g_cntpct{false};
bool g_pacga_stubs = true;
bool g_soft_pacga = false;
std::array<uint64_t, 2> g_generic_key;

fpsimd_context* fp_context(mcontext_t& m) {
  auto* p = m.__reserved;
  auto* end = p + sizeof m.__reserved;
  while (static_cast<size_t>(end - p) >= sizeof(_aarch64_ctx)) {
    auto* header = reinterpret_cast<_aarch64_ctx*>(p);
    if (header->size < sizeof *header || (header->size & 15) || header->size > end - p)
      break;
    if (header->magic == FPSIMD_MAGIC && header->size == sizeof(fpsimd_context))
      return reinterpret_cast<fpsimd_context*>(p);
    p += header->size;
  }
  return nullptr;
}

// FJCVTZS truncates toward zero modulo 2^32. The Z flag records whether the
// signed conversion was exact, with negative zero treated as inexact.
bool jscvt(mcontext_t& m, uint32_t insn) {
  auto* fp = fp_context(m);
  if (!fp || (fp->fpcr & 3)) return false;  // Alternate FP modes (AH/FIZ).
  const uint64_t bits = fp->vregs[(insn >> 5) & 31];
  const unsigned exponent = (bits >> 52) & 0x7ff;
  const uint64_t fraction = bits & ((1ull << 52) - 1);
  const bool negative = bits >> 63;
  constexpr uint32_t kInvalid = 1u, kInexact = 1u << 4, kInputDenormal = 1u << 7;
  uint32_t result = 0, exception = 0;
  bool exact = bits == 0;

  if (exponent == 0x7ff) {
    exception = kInvalid;
  } else if (exponent < 1023) {
    if (exponent || fraction)
      exception = exponent == 0 && (fp->fpcr & (1u << 24)) ? kInputDenormal : kInexact;
  } else {
    const unsigned shift = exponent - 1023;
    const uint64_t significand = (1ull << 52) | fraction;
    uint64_t magnitude = 0;
    bool integral = true;
    if (shift < 52) {
      const unsigned right = 52 - shift;
      magnitude = significand >> right;
      integral = (significand & ((1ull << right) - 1)) == 0;
    } else if (shift < 84) {
      magnitude = significand << (shift - 52);
    }
    result = static_cast<uint32_t>(negative ? 0 - magnitude : magnitude);
    const bool in_range = shift <= 31 && magnitude <= (negative ? 0x80000000ull : 0x7fffffffull);
    exception = !in_range ? kInvalid : !integral ? kInexact : 0;
    exact = exception == 0;
  }
  if (fp->fpcr & (exception << 8)) return false;  // Trapping FP exceptions.
  fp->fpsr |= exception;
  if ((insn & 31) != 31) m.regs[insn & 31] = result;
  m.pstate = (m.pstate & ~0xf0000000ull) | (exact ? 1ull << 30 : 0);
  m.pc += 4;
  return true;
}

// FRINT{32,64}{Z,X} (FEAT_FRINTTS), scalar: round to an integral value that fits a 32- or 64-bit
// integer, toward zero (Z) or as FPCR says (X); NaN, infinities and what does not fit give the most
// negative such integer and Invalid. JavaScriptCore's JIT emits them where the CPU is Apple's.
bool frintts(mcontext_t& m, uint32_t insn) {
  auto* fp = fp_context(m);
  if (!fp || (fp->fpcr & 3)) return false;  // Alternate FP modes (AH/FIZ).
  const bool dbl = insn & (1u << 22), x = insn & (1u << 15), wide = insn & (1u << 16);
  const unsigned rn = (insn >> 5) & 31, rd = insn & 31;
  double v;
  if (dbl) memcpy(&v, &fp->vregs[rn], 8);
  else { float f; memcpy(&f, &fp->vregs[rn], 4); v = f; }
  double r;
  if (!x) {
    r = std::trunc(v);
  } else {
    static constexpr int kModes[] = {FE_TONEAREST, FE_UPWARD, FE_DOWNWARD, FE_TOWARDZERO};
    const int saved = fegetround();
    fesetround(kModes[(fp->fpcr >> 22) & 3]);
    r = std::nearbyint(v);
    fesetround(saved);
  }
  const double limit = wide ? 0x1p63 : 0x1p31;
  uint32_t exception = 0;
  if (std::isnan(v) || r < -limit || r >= limit) r = -limit, exception = 1;  // Invalid
  else if (r != v) exception = 1u << 4;                                      // Inexact
  if (fp->fpcr & (exception << 8)) return false;  // Trapping FP exceptions.
  fp->fpsr |= exception;
  fp->vregs[rd] = 0;
  if (dbl) memcpy(&fp->vregs[rd], &r, 8);
  else { const float f = static_cast<float>(r); memcpy(&fp->vregs[rd], &f, 4); }
  m.pc += 4;
  return true;
}

// Software PACGA yields a keyed 32-bit code in the upper half of the result
// (kernel/pacga.cpp). Keep the key across guest forks so related processes compute the
// same code; the stubs that replace a trapping PACGA read this same key (patch_pacga).
uint64_t generic_code(uint64_t pointer, uint64_t modifier) {
  return pacga::code(g_generic_key.data(), pointer, modifier);
}

// PACGA Xd, Xn, Xm|SP.
bool generic_pac(mcontext_t& m, unsigned rm, unsigned rn, unsigned rd) {
  if (rd != 31) m.regs[rd] = generic_code(rn == 31 ? 0 : m.regs[rn], rm == 31 ? m.sp : m.regs[rm]);
  m.pc += 4;
  return true;
}

// ---- traps replaced by plain instructions ----
//
// Each instruction the processor lacks costs a signal and its return, some microseconds, every
// time. The shared cache has its plain forms already (tools/fwprep/cache.go); the programs, their
// frameworks and the GPU's Metal bundle have not, and nearly every function of theirs returns with
// one. So the first trap in a page of such an image rewrites the page: only the pages that run are
// copied, and only what the Mach-O header calls instructions is looked at. PACGA and FJCVTZS have no
// plain form and go on being done in software.
plain_forms::CodeRanges g_ranges;
Lock g_ranges_lock;

plain_forms::Lacks lacks() {
  return {g_address_pac, g_rcpc, g_cntpct.load(std::memory_order_relaxed)};
}

// The trap at pc: true when its page has been rewritten and the instruction is to run again.
bool rewrite_page(uint64_t pc) {
  static uint32_t words[vm::kPage / 4];  // (under the lock)
  const auto l = lacks();
  if (!l.address_pac && !l.rcpc && !l.cntpct) return false;
  Hold hold(g_ranges_lock);
  if (!g_ranges.contains(pc)) return false;
  const uint64_t page = vm::round_down(pc), page_end = page + vm::kPage;
  // Runs of sections are written each for itself: what lies between them may not even be mapped.
  bool done = false;
  for (int i = 0; i < g_ranges.count; ++i) {
    const auto& r = g_ranges.ranges[i];
    const uint64_t lo = r.lo > page ? r.lo : page;
    const uint64_t hi = r.hi < page_end ? r.hi : page_end;
    if (lo >= hi) continue;
    const size_t count = (hi - lo) / 4;
    if (!trap::copy_in(words, lo, count * 4)) continue;
    bool changed = false;
    for (size_t k = 0; k < count; ++k)
      if (const uint32_t p = plain_forms::plain_form(words[k], l)) words[k] = p, changed = true;
    if (!changed) continue;
    if (!vm::write_code(lo, words, count * 4)) continue;
    if (pc >= lo && pc < hi) done = true;
  }
  return done;
}

// The trap at pc was taken before another thread rewrote its page: the word is plain by now.
bool rewritten_meanwhile(uint64_t pc) {
  const auto l = lacks();
  if (!l.address_pac && !l.rcpc && !l.cntpct) return false;
  Hold hold(g_ranges_lock);
  uint32_t insn = 0;
  return g_ranges.contains(pc) && trap::copy_in(&insn, pc, sizeof insn) && plain_forms::is_plain(insn);
}

// The cache already contains unsigned addresses and ikernel disables guest
// address-authentication keys on hosts that implement them. The shared cache's
// authenticated branches, PAC/AUT, XPACD and most LDRAA are rewritten to plain forms when
// it is prepared, and XPACI and the stubs' BRAA where fwprep ran on a host without PAuth
// (tools/fwprep/cache.go: rewriteCode); what reaches here is the LDRAA whose offset no LDR
// takes, corecrypto, and code outside the cache (dyld, the programs).
bool address_pac(mcontext_t& m, uint32_t insn) {
  const uint32_t op = insn & 0xffffe000u;
  const uint32_t unary = insn & 0xffffffe0u;
  if (op == 0xdac10000u || (op == 0xdac12000u && ((insn >> 5) & 31) == 31) ||
      unary == 0xdac143e0u || unary == 0xdac147e0u) {
    m.pc += 4;  // PAC/AUT, their zero-modifier variants, and XPAC.
    return true;
  }

  const uint32_t branch = insn & 0xffdff800u;
  const bool reg_branch = branch == 0xd71f0800u ||
      (branch == 0xd61f0800u && (insn & 31) == 31);
  const bool ret = insn == 0xd65f0bffu || insn == 0xd65f0fffu;
  if (reg_branch || ret) {
    const unsigned reg = ret ? 30 : (insn >> 5) & 31;
    if (reg == 31) return false;
    const uint64_t target = m.regs[reg];
    if ((target & 3) || !vm::range_in_guest(target, 4)) return false;
    if (!ret && (insn & (1u << 21))) m.regs[30] = m.pc + 4;
    m.pc = target;
    return true;
  }

  if ((insn & 0xff200400u) != 0xf8200400u) return false;  // LDRAA/LDRAB.
  const unsigned rn = (insn >> 5) & 31;
  const unsigned rt = insn & 31;
  const bool write_back = insn & (1u << 11);
  if (write_back && rn == rt && rn != 31) return false;
  if (rn == 31 && (m.sp & 15)) return false;
  const int imm = static_cast<int>((insn >> 12) & 0x1ff) - static_cast<int>((insn >> 13) & 0x200);
  const uint64_t addr = (rn == 31 ? m.sp : m.regs[rn]) + imm * 8;
  uint64_t value;
  if (!vm::range_in_guest(addr, sizeof value)) return false;
  iovec local{&value, sizeof value};
  iovec remote{reinterpret_cast<void*>(addr), sizeof value};
  // A bad guest operand should fail without faulting in the host signal handler.
  const int saved_errno = errno;
  const auto bytes = process_vm_readv(getpid(), &local, 1, &remote, 1, 0);
  errno = saved_errno;
  if (bytes != sizeof value) return false;
  if (rt != 31) m.regs[rt] = value;
  if (write_back) {
    if (rn == 31) m.sp = addr;
    else m.regs[rn] = addr;
  }
  m.pc += 4;
  return true;
}

// LDAPR{B,H}: a load-acquire, done as LDAR's stronger one. The shared cache's are LDAR
// already where fwprep ran on a host without RCpc (tools/fwprep/cache.go); this is for the
// rest (corecrypto, dyld, the programs).
bool ldapr(mcontext_t& m, uint32_t insn) {
  const unsigned size = 1u << (insn >> 30);
  const unsigned rn = (insn >> 5) & 31;
  const unsigned rt = insn & 31;
  const uint64_t addr = rn == 31 ? m.sp : m.regs[rn];
  // What the hardware would fault on faults here too: unaligned, or not readable (looked at
  // without touching it, so as not to fault in the signal handler).
  if ((addr & (size - 1)) || !vm::range_in_guest(addr, size)) return false;
  uint64_t probe;
  iovec local{&probe, size};
  iovec remote{reinterpret_cast<void*>(addr), size};
  const int saved_errno = errno;
  const auto bytes = process_vm_readv(getpid(), &local, 1, &remote, 1, 0);
  errno = saved_errno;
  if (bytes != static_cast<ssize_t>(size)) return false;
  uint64_t value;
  switch (size) {
    case 1: value = __atomic_load_n(reinterpret_cast<uint8_t*>(addr), __ATOMIC_ACQUIRE); break;
    case 2: value = __atomic_load_n(reinterpret_cast<uint16_t*>(addr), __ATOMIC_ACQUIRE); break;
    case 4: value = __atomic_load_n(reinterpret_cast<uint32_t*>(addr), __ATOMIC_ACQUIRE); break;
    default: value = __atomic_load_n(reinterpret_cast<uint64_t*>(addr), __ATOMIC_ACQUIRE); break;
  }
  if (rt != 31) m.regs[rt] = value;
  m.pc += 4;
  return true;
}

// FEAT_LRCPC2 (LDAPUR{B,H,SB,SH,SW,}, STLUR{B,H,}): unscaled-offset load-acquire RCpc and
// store-release instructions introduced in Armv8.4-A. Apple Silicon binaries (such as
// Firefox and Rustudio on macOS) emit these unconditionally, trapping with SIGILL on
// hosts that have FEAT_LRCPC (HWCAP_LRCPC) but lack FEAT_LRCPC2 (HWCAP_ILRCPC).
bool rcpc2(mcontext_t& m, uint32_t insn) {
  const unsigned size_bits = insn >> 30;
  const unsigned opc = (insn >> 22) & 3u;
  // Unallocated encodings: size=10 opc=11, size=11 opc=10/11.
  if ((size_bits == 2 && opc == 3) || (size_bits == 3 && opc >= 2)) return false;

  const unsigned size = 1u << size_bits;
  const unsigned rn = (insn >> 5) & 31u;
  const unsigned rt = insn & 31u;
  if (rn == 31 && (m.sp & 15)) return false;  // CheckSPAlignment()

  const int raw_imm = static_cast<int>((insn >> 12) & 0x1ffu);
  const int imm = raw_imm >= 256 ? raw_imm - 512 : raw_imm;
  const uint64_t addr = (rn == 31 ? m.sp : m.regs[rn]) + static_cast<uint64_t>(static_cast<int64_t>(imm));
  if (!vm::range_in_guest(addr, size)) return false;

  if (opc == 0) {
    const uint64_t value = rt == 31 ? 0 : m.regs[rt];
    if (idroid_guest_store_rel(reinterpret_cast<void*>(addr), value, size) < 0) return false;
    m.pc += 4;
    return true;
  }

  uint64_t value = 0;
  if (idroid_guest_load_acq(reinterpret_cast<const void*>(addr), &value, size) < 0) return false;
  if (opc == 2) {
    // Sign-extend to 64 bits (LDAPURSB X, LDAPURSH X, LDAPURSW X).
    switch (size) {
      case 1: value = static_cast<uint64_t>(static_cast<int64_t>(static_cast<int8_t>(value))); break;
      case 2: value = static_cast<uint64_t>(static_cast<int64_t>(static_cast<int16_t>(value))); break;
      default: value = static_cast<uint64_t>(static_cast<int64_t>(static_cast<int32_t>(value))); break;
    }
  } else if (opc == 3) {
    // Sign-extend to 32 bits, zero-extended into the 64-bit register (LDAPURSB W, LDAPURSH W).
    switch (size) {
      case 1: value = static_cast<uint32_t>(static_cast<int32_t>(static_cast<int8_t>(value))); break;
      default: value = static_cast<uint32_t>(static_cast<int32_t>(static_cast<int16_t>(value))); break;
    }
  }
  if (rt != 31) m.regs[rt] = value;
  m.pc += 4;
  return true;
}

// FEAT_SHA3 (EOR3, BCAX, RAX1, XAR): Apple Silicon arm64e binaries (such as macOS
// Installer Progress and SecurityAgent) emit these without a runtime capability check,
// trapping with SIGILL on ARMv8.2-A CPUs like Cortex-A76/A55.
bool sha3(mcontext_t& m, uint32_t insn) {
  auto* fp = fp_context(m);
  if (!fp) return false;
  const unsigned rd = insn & 31;
  const unsigned rn = (insn >> 5) & 31;
  const unsigned rm = (insn >> 16) & 31;
  if ((insn & 0xffe08000u) == 0xce000000u) {  // EOR3 Vd.16B, Vn.16B, Vm.16B, Va.16B
    const unsigned ra = (insn >> 10) & 31;
    fp->vregs[rd] = fp->vregs[rn] ^ fp->vregs[rm] ^ fp->vregs[ra];
  } else if ((insn & 0xffe08000u) == 0xce200000u) {  // BCAX Vd.16B, Vn.16B, Vm.16B, Va.16B
    const unsigned ra = (insn >> 10) & 31;
    fp->vregs[rd] = fp->vregs[rn] ^ (fp->vregs[rm] & ~fp->vregs[ra]);
  } else if ((insn & 0xffe0fc00u) == 0xce608c00u) {  // RAX1 Vd.2D, Vn.2D, Vm.2D
    uint64_t n[2], b[2], d[2];
    memcpy(n, &fp->vregs[rn], sizeof n);
    memcpy(b, &fp->vregs[rm], sizeof b);
    d[0] = n[0] ^ std::rotl(b[0], 1);
    d[1] = n[1] ^ std::rotl(b[1], 1);
    memcpy(&fp->vregs[rd], d, sizeof d);
  } else if ((insn & 0xffe00000u) == 0xce800000u) {  // XAR Vd.2D, Vn.2D, Vm.2D, #imm6
    const int imm6 = static_cast<int>((insn >> 10) & 63u);
    uint64_t n[2], b[2], d[2];
    memcpy(n, &fp->vregs[rn], sizeof n);
    memcpy(b, &fp->vregs[rm], sizeof b);
    d[0] = std::rotr(n[0] ^ b[0], imm6);
    d[1] = std::rotr(n[1] ^ b[1], imm6);
    memcpy(&fp->vregs[rd], d, sizeof d);
  } else if ((insn & 0xffe0f000u) == 0xce608000u || (insn & 0xfffffc00u) == 0xcec08000u) {
    // FEAT_SHA512 (SHA512H, SHA512H2, SHA512SU1, SHA512SU0): BoringSSL's SHA-512 (Brave) uses
    // them on Apple Silicon. Element 0 is the low half of each register.
    uint64_t x[2], y[2], w[2], t[2];
    memcpy(x, &fp->vregs[rn], sizeof x);
    memcpy(y, &fp->vregs[rm], sizeof y);
    memcpy(w, &fp->vregs[rd], sizeof w);
    auto s1 = [](uint64_t v) { return std::rotr(v, 14) ^ std::rotr(v, 18) ^ std::rotr(v, 41); };
    auto s0 = [](uint64_t v) { return std::rotr(v, 28) ^ std::rotr(v, 34) ^ std::rotr(v, 39); };
    if ((insn & 0xfffffc00u) == 0xcec08000u) {  // SHA512SU0 Vd.2D, Vn.2D
      t[0] = w[0] + (std::rotr(w[1], 1) ^ std::rotr(w[1], 8) ^ (w[1] >> 7));
      t[1] = w[1] + (std::rotr(x[0], 1) ^ std::rotr(x[0], 8) ^ (x[0] >> 7));
    } else if (((insn >> 10) & 3) == 0) {  // SHA512H Qd, Qn, Vm.2D
      t[1] = ((y[1] & x[0]) ^ (~y[1] & x[1])) + s1(y[1]) + w[1];
      const uint64_t tmp = t[1] + y[0];
      t[0] = ((tmp & y[1]) ^ (~tmp & x[0])) + s1(tmp) + w[0];
    } else if (((insn >> 10) & 3) == 1) {  // SHA512H2 Qd, Qn, Vm.2D
      t[1] = ((x[0] & y[1]) ^ (x[0] & y[0]) ^ (y[1] & y[0])) + s0(y[0]) + w[1];
      t[0] = ((t[1] & y[0]) ^ (t[1] & y[1]) ^ (y[1] & y[0])) + s0(t[1]) + w[0];
    } else {  // SHA512SU1 Vd.2D, Vn.2D, Vm.2D
      t[1] = w[1] + (std::rotr(x[1], 19) ^ std::rotr(x[1], 61) ^ (x[1] >> 6)) + y[1];
      t[0] = w[0] + (std::rotr(x[0], 19) ^ std::rotr(x[0], 61) ^ (x[0] >> 6)) + y[0];
    }
    memcpy(&fp->vregs[rd], t, sizeof t);
  } else {
    return false;
  }
  m.pc += 4;
  return true;
}

// Experimental clean-room software fallback for ARMv8.1 LSE atomics on ARMv8.0 CPUs lacking
// HWCAP_ATOMICS (e.g. Cortex-A53/A73). Encodings follow the public ARMv8 Architecture Reference
// Manual; operations compile to baseline ARMv8.0 LL/SC loops (ldxr/stxr, ldxp/stxp).
// Never entered on hosts with hardware LSE.
int lse_order(bool acquire, bool release) {
  if (acquire && release) return __ATOMIC_ACQ_REL;
  if (acquire) return __ATOMIC_ACQUIRE;
  if (release) return __ATOMIC_RELEASE;
  return __ATOMIC_RELAXED;
}

template <typename T>
T lse_rmw(uintptr_t addr, unsigned opc, bool o3, T arg, int order) {
  using S = std::make_signed_t<T>;
  auto* ptr = reinterpret_cast<T*>(addr);
  if (o3) return __atomic_exchange_n(ptr, arg, order);
  switch (opc) {
    case 0: return __atomic_fetch_add(ptr, arg, order);
    case 1: return __atomic_fetch_and(ptr, static_cast<T>(~arg), order);
    case 2: return __atomic_fetch_xor(ptr, arg, order);
    case 3: return __atomic_fetch_or(ptr, arg, order);
    default: {
      T old_v = __atomic_load_n(ptr, __ATOMIC_RELAXED);
      for (;;) {
        T next_v = old_v;
        if (opc == 4) next_v = static_cast<S>(arg) > static_cast<S>(old_v) ? arg : old_v;
        else if (opc == 5) next_v = static_cast<S>(arg) < static_cast<S>(old_v) ? arg : old_v;
        else if (opc == 6) next_v = arg > old_v ? arg : old_v;
        else next_v = arg < old_v ? arg : old_v;
        if (__atomic_compare_exchange_n(ptr, &old_v, next_v, /*weak=*/true, order, __ATOMIC_RELAXED))
          return old_v;
      }
    }
  }
}

template <typename T>
T lse_cas(uintptr_t addr, T expected, T desired, int order) {
  auto* ptr = reinterpret_cast<T*>(addr);
  const int fail_order = (order == __ATOMIC_ACQ_REL || order == __ATOMIC_ACQUIRE)
                             ? __ATOMIC_ACQUIRE
                             : __ATOMIC_RELAXED;
  __atomic_compare_exchange_n(ptr, &expected, desired, /*weak=*/false, order, fail_order);
  return expected;
}

bool lse_atomic(mcontext_t& m, uint32_t insn) {
  // Atomic memory operations: LD{ADD,CLR,EOR,SET,SMAX,SMIN,UMAX,UMIN} / ST<op> / SWP
  if ((insn & 0x3f200c00u) == 0x38200000u) {
    const bool o3 = (insn & (1u << 15)) != 0;
    const unsigned opc = (insn >> 12) & 7u;
    if (o3 && opc != 0) return false;  // Exclude LDAPR and reserved encodings.
    const unsigned size = insn >> 30;
    const size_t bytes = size_t{1} << size;
    const unsigned rs = (insn >> 16) & 31u;
    const unsigned rn = (insn >> 5) & 31u;
    const unsigned rt = insn & 31u;
    const bool acquire = (insn & (1u << 23)) != 0 && rt != 31u;  // ST<op> ignores Acquire.
    const bool release = (insn & (1u << 22)) != 0;
    const uint64_t addr = rn == 31u ? m.sp : m.regs[rn];
    if (addr & (bytes - 1u)) return false;
    uint8_t probe[8];
    if (!trap::copy_in(probe, addr, bytes)) return false;
    const uint64_t arg = rs == 31u ? 0 : m.regs[rs];
    const int order = lse_order(acquire, release);
    uint64_t old_v = 0;
    switch (size) {
      case 0: old_v = lse_rmw<uint8_t>(addr, opc, o3, static_cast<uint8_t>(arg), order); break;
      case 1: old_v = lse_rmw<uint16_t>(addr, opc, o3, static_cast<uint16_t>(arg), order); break;
      case 2: old_v = lse_rmw<uint32_t>(addr, opc, o3, static_cast<uint32_t>(arg), order); break;
      case 3: old_v = lse_rmw<uint64_t>(addr, opc, o3, arg, order); break;
    }
    if (rt != 31u) m.regs[rt] = old_v;
    m.pc += 4;
    return true;
  }
  // Compare-and-swap: CAS/CASA/CASL/CASAL (B/H/W/X) â€” bit 22 (L/acquire) must be masked out.
  if ((insn & 0x3fa07c00u) == 0x08a07c00u) {
    const unsigned size = insn >> 30;
    const size_t bytes = size_t{1} << size;
    const bool acquire = (insn & (1u << 22)) != 0;
    const bool release = (insn & (1u << 15)) != 0;
    const unsigned rs = (insn >> 16) & 31u;
    const unsigned rn = (insn >> 5) & 31u;
    const unsigned rt = insn & 31u;
    const uint64_t addr = rn == 31u ? m.sp : m.regs[rn];
    if (addr & (bytes - 1u)) return false;
    uint8_t probe[8];
    if (!trap::copy_in(probe, addr, bytes)) return false;
    const uint64_t exp_v = rs == 31u ? 0 : m.regs[rs];
    const uint64_t des_v = rt == 31u ? 0 : m.regs[rt];
    const int order = lse_order(acquire, release);
    uint64_t old_v = 0;
    switch (size) {
      case 0: old_v = lse_cas<uint8_t>(addr, static_cast<uint8_t>(exp_v), static_cast<uint8_t>(des_v), order); break;
      case 1: old_v = lse_cas<uint16_t>(addr, static_cast<uint16_t>(exp_v), static_cast<uint16_t>(des_v), order); break;
      case 2: old_v = lse_cas<uint32_t>(addr, static_cast<uint32_t>(exp_v), static_cast<uint32_t>(des_v), order); break;
      case 3: old_v = lse_cas<uint64_t>(addr, exp_v, des_v, order); break;
    }
    if (rs != 31u) m.regs[rs] = old_v;
    m.pc += 4;
    return true;
  }
  // Compare-and-swap pair: CASP/CASPA/CASPL/CASPAL (W pair = 8B, X pair = 16B) â€” mask bit 22 (L).
  if ((insn & 0xbfa07c00u) == 0x08207c00u) {
    const bool wide = (insn & (1u << 30)) != 0;
    const size_t bytes = wide ? 16u : 8u;
    const bool acquire = (insn & (1u << 22)) != 0;
    const bool release = (insn & (1u << 15)) != 0;
    const unsigned rs = (insn >> 16) & 31u;
    const unsigned rn = (insn >> 5) & 31u;
    const unsigned rt = insn & 31u;
    if ((rs & 1u) || (rt & 1u)) return false;
    const uint64_t addr = rn == 31u ? m.sp : m.regs[rn];
    if (addr & (bytes - 1u)) return false;
    uint8_t probe[16];
    if (!trap::copy_in(probe, addr, bytes)) return false;
    const uint64_t exp_lo = rs >= 30u ? (rs == 30u ? m.regs[30] : 0) : m.regs[rs];
    const uint64_t exp_hi = rs >= 30u ? 0 : m.regs[rs + 1u];
    const uint64_t des_lo = rt >= 30u ? (rt == 30u ? m.regs[30] : 0) : m.regs[rt];
    const uint64_t des_hi = rt >= 30u ? 0 : m.regs[rt + 1u];
    if (!wide) {
      const uint64_t exp_p = (exp_lo & 0xffffffffull) | ((exp_hi & 0xffffffffull) << 32);
      const uint64_t des_p = (des_lo & 0xffffffffull) | ((des_hi & 0xffffffffull) << 32);
      const uint64_t old_p = lse_cas<uint64_t>(addr, exp_p, des_p, lse_order(acquire, release));
      if (rs != 31u) m.regs[rs] = old_p & 0xffffffffull;
      if (rs + 1u < 31u) m.regs[rs + 1u] = old_p >> 32;
      m.pc += 4;
      return true;
    }
#if defined(__aarch64__)
    uint64_t old_lo = 0, old_hi = 0;
    uint32_t status = 0;
    do {
      if (acquire)
        asm volatile("ldaxp %0, %1, [%2]" : "=&r"(old_lo), "=&r"(old_hi) : "r"(addr) : "memory");
      else
        asm volatile("ldxp %0, %1, [%2]" : "=&r"(old_lo), "=&r"(old_hi) : "r"(addr) : "memory");
      if (old_lo != exp_lo || old_hi != exp_hi) {
        asm volatile("clrex" ::: "memory");
        break;
      }
      if (release)
        asm volatile("stlxp %w0, %1, %2, [%3]"
                     : "=&r"(status)
                     : "r"(des_lo), "r"(des_hi), "r"(addr)
                     : "memory");
      else
        asm volatile("stxp %w0, %1, %2, [%3]"
                     : "=&r"(status)
                     : "r"(des_lo), "r"(des_hi), "r"(addr)
                     : "memory");
    } while (status != 0);
    if (rs != 31u) m.regs[rs] = old_lo;
    if (rs + 1u < 31u) m.regs[rs + 1u] = old_hi;
    m.pc += 4;
    return true;
#else
    return false;
#endif
  }
  return false;
}

// Optional ARMv8.0 CRC32/CRC32C (used heavily by APFS/newfs_apfs) and ARMv8.4 FlagM fallbacks.
bool crc32(mcontext_t& m, uint32_t insn) {
  const bool sf = (insn >> 31) != 0;
  const unsigned sz = (insn >> 10) & 3u;
  if (sf ? (sz != 3u) : (sz == 3u)) return false;
  const bool castagnoli = (insn & (1u << 12)) != 0;
  const unsigned rm = (insn >> 16) & 31u;
  const unsigned rn = (insn >> 5) & 31u;
  const unsigned rd = insn & 31u;
  uint32_t crc = rn == 31u ? 0u : static_cast<uint32_t>(m.regs[rn]);
  const uint64_t val = rm == 31u ? 0ull : m.regs[rm];
  const unsigned nbytes = 1u << sz;
  const uint32_t poly = castagnoli ? 0x82f63b78u : 0xedb88320u;
  for (unsigned b = 0; b < nbytes; ++b) {
    crc ^= static_cast<uint32_t>((val >> (8u * b)) & 0xffu);
    for (int i = 0; i < 8; ++i) crc = (crc & 1u) ? ((crc >> 1) ^ poly) : (crc >> 1);
  }
  if (rd != 31u) m.regs[rd] = crc;
  m.pc += 4;
  return true;
}

bool flagm(mcontext_t& m, uint32_t insn) {
  if (insn == 0xd500401fu) {  // CFINV
    m.pstate ^= 1ull << 29;
    m.pc += 4;
    return true;
  }
  if ((insn & 0xffffbc1fu) == 0x3a00080du) {  // SETF8 / SETF16
    const bool is16 = (insn & (1u << 14)) != 0;
    const unsigned rn = (insn >> 5) & 31u;
    const uint32_t v = rn == 31u ? 0u : static_cast<uint32_t>(m.regs[rn]);
    const uint64_t n = is16 ? ((v >> 15) & 1u) : ((v >> 7) & 1u);
    const uint64_t z = ((is16 ? (v & 0xffffu) : (v & 0xffu)) == 0) ? 1u : 0u;
    const uint64_t ov = is16 ? (((v >> 16) ^ (v >> 15)) & 1u) : (((v >> 8) ^ (v >> 7)) & 1u);
    m.pstate = (m.pstate & ~0xd0000000ull) | (n << 31) | (z << 30) | (ov << 28);
    m.pc += 4;
    return true;
  }
  if ((insn & 0xffe07c10u) == 0xba000400u) {  // RMIF
    const unsigned rn = (insn >> 5) & 31u;
    const int shift = static_cast<int>((insn >> 15) & 63u);
    const uint64_t mask = insn & 0xfu;
    const uint64_t val = rn == 31u ? 0ull : m.regs[rn];
    const uint64_t nzcv = std::rotr(val, shift) & 0xfu;
    m.pstate = (m.pstate & ~(mask << 28)) | ((nzcv & mask) << 28);
    m.pc += 4;
    return true;
  }
  return false;
}

// Clean-room IEEE-754 half-precision (FEAT_FP16 / HWCAP_FPHP) scalar emulation for ARMv8.0 CPUs
// such as Snapdragon 685 / SM6225 (Cortex-A73/A53), where backboardd and audiomxd trap on FMOV H.
// Pure integer/float helpers ensure ikernel itself emits zero host FP16 instructions.
float fp16_to_f32(uint16_t h) {
  const uint32_t sign = static_cast<uint32_t>(h & 0x8000u) << 16;
  const uint32_t exp = (h >> 10) & 0x1fu;
  const uint32_t frac = h & 0x03ffu;
  uint32_t bits = 0;
  if (exp == 0) {
    if (frac == 0) {
      bits = sign;
    } else {
      uint32_t e = 127 - 14;
      uint32_t m = frac;
      while ((m & 0x0400u) == 0) { m <<= 1; --e; }
      m &= 0x03ffu;
      bits = sign | (e << 23) | (m << 13);
    }
  } else if (exp == 31) {
    bits = sign | 0x7f800000u | (frac ? (frac << 13) | 0x00400000u : 0u);
  } else {
    bits = sign | ((exp + (127 - 15)) << 23) | (frac << 13);
  }
  float f;
  memcpy(&f, &bits, sizeof f);
  return f;
}

uint16_t f32_to_fp16(float f) {
  uint32_t bits;
  memcpy(&bits, &f, sizeof bits);
  const uint16_t sign = static_cast<uint16_t>((bits >> 16) & 0x8000u);
  const int32_t exp = static_cast<int32_t>((bits >> 23) & 0xffu) - 127 + 15;
  const uint32_t frac = bits & 0x007fffffu;
  if ((bits & 0x7f800000u) == 0x7f800000u) {
    return static_cast<uint16_t>(sign | 0x7c00u | (frac ? 0x0200u : 0u));
  }
  if (exp >= 31) return static_cast<uint16_t>(sign | 0x7c00u);
  if (exp <= 0) {
    if (exp < -10) return sign;
    const uint32_t m = (frac | 0x00800000u) >> (1 - exp);
    const uint32_t rem = (frac | 0x00800000u) & ((1u << (1 - exp)) - 1u);
    uint32_t h_m = m >> 13;
    const uint32_t round_bit = (m >> 12) & 1u;
    const uint32_t sticky = ((m & 0x0fffu) != 0 || rem != 0) ? 1u : 0u;
    if (round_bit && (sticky || (h_m & 1u))) ++h_m;
    return static_cast<uint16_t>(sign | h_m);
  }
  uint32_t h_m = frac >> 13;
  const uint32_t round_bit = (frac >> 12) & 1u;
  const uint32_t sticky = (frac & 0x0fffu) != 0 ? 1u : 0u;
  if (round_bit && (sticky || (h_m & 1u))) {
    ++h_m;
    if (h_m == 0x0400u) {
      h_m = 0;
      const int32_t ne = exp + 1;
      if (ne >= 31) return static_cast<uint16_t>(sign | 0x7c00u);
      return static_cast<uint16_t>(sign | (static_cast<uint32_t>(ne) << 10));
    }
  }
  return static_cast<uint16_t>(sign | (static_cast<uint32_t>(exp) << 10) | h_m);
}

uint16_t read_h(const fpsimd_context* fp, unsigned reg) {
  uint16_t v;
  memcpy(&v, &fp->vregs[reg], sizeof v);
  return v;
}

void write_h(fpsimd_context* fp, unsigned reg, uint16_t v) {
  const __uint128_t z = v;
  memcpy(&fp->vregs[reg], &z, sizeof z);
}

bool cond_holds(uint64_t pstate, unsigned cond) {
  const bool n = (pstate >> 31) & 1u;
  const bool z = (pstate >> 30) & 1u;
  const bool c = (pstate >> 29) & 1u;
  const bool v = (pstate >> 28) & 1u;
  bool r = false;
  switch (cond >> 1) {
    case 0: r = z; break;
    case 1: r = c; break;
    case 2: r = n; break;
    case 3: r = v; break;
    case 4: r = c && !z; break;
    case 5: r = n == v; break;
    case 6: r = !z && (n == v); break;
    case 7: return true;
  }
  return (cond & 1u) ? !r : r;
}

uint64_t fcmp_nzcv(float a, float b) {
  if (std::isnan(a) || std::isnan(b)) return 0x3ull << 28;
  if (a == b) return 0x6ull << 28;
  if (a < b) return 0x8ull << 28;
  return 0x2ull << 28;
}

bool fp16_scalar(mcontext_t& m, uint32_t insn) {
  auto* fp = fp_context(m);
  if (!fp) return false;
  const unsigned rd = insn & 31u;
  const unsigned rn = (insn >> 5) & 31u;
  const unsigned rm = (insn >> 16) & 31u;

  // FMOV Hd, #imm8 (e.g. 0x1eee1009 = FMOV H9, #1.0; 0x1ee11001 = FMOV H1, #3.0).
  if ((insn & 0xffe01fe0u) == 0x1ee01000u) {
    const uint32_t imm8 = (insn >> 13) & 0xffu;
    const uint16_t sign = static_cast<uint16_t>((imm8 & 0x80u) << 8);
    const uint16_t exp = static_cast<uint16_t>(((imm8 & 0x40u) ? 0x0cu : 0x10u) | ((imm8 >> 4) & 3u));
    const uint16_t frac = static_cast<uint16_t>((imm8 & 0x0fu) << 6);
    write_h(fp, rd, static_cast<uint16_t>(sign | (exp << 10) | frac));
    m.pc += 4;
    return true;
  }

  // 1-source FP16: FMOV, FABS, FNEG, FSQRT, FRINT*. (Skip FCVT to/from S/D opcodes 4,5,7.)
  if ((insn & 0xffe07c00u) == 0x1ee04000u) {
    const unsigned opc = (insn >> 15) & 0x3fu;
    const uint16_t hn = read_h(fp, rn);
    uint16_t out = 0;
    if (opc == 0) out = hn;
    else if (opc == 1) out = static_cast<uint16_t>(hn & 0x7fffu);
    else if (opc == 2) out = static_cast<uint16_t>(hn ^ 0x8000u);
    else if (opc == 3) out = f32_to_fp16(std::sqrt(fp16_to_f32(hn)));
    else if (opc >= 8 && opc <= 15 && opc != 13) {
      const float v = fp16_to_f32(hn);
      float r = v;
      if (opc == 10) r = std::ceil(v);
      else if (opc == 11) r = std::floor(v);
      else if (opc == 12) r = std::trunc(v);
      else if (opc == 14) r = std::round(v);
      else if (opc == 8) r = std::rint(v);
      else {
        static constexpr int kModes[] = {FE_TONEAREST, FE_UPWARD, FE_DOWNWARD, FE_TOWARDZERO};
        const int saved = fegetround();
        fesetround(kModes[(fp->fpcr >> 22) & 3]);
        r = std::nearbyint(v);
        fesetround(saved);
      }
      out = f32_to_fp16(r);
    } else {
      return false;
    }
    write_h(fp, rd, out);
    m.pc += 4;
    return true;
  }

  // 2-source FP16: FMUL, FDIV, FADD, FSUB, FMAX, FMIN, FMAXNM, FMINNM, FNMUL.
  if ((insn & 0xffe00c00u) == 0x1ee00800u) {
    const unsigned opc = (insn >> 12) & 0xfu;
    const float a = fp16_to_f32(read_h(fp, rn));
    const float b = fp16_to_f32(read_h(fp, rm));
    float r = 0.0f;
    switch (opc) {
      case 0: r = a * b; break;
      case 1: r = a / b; break;
      case 2: r = a + b; break;
      case 3: r = a - b; break;
      case 4: r = (std::isnan(a) || std::isnan(b)) ? std::numeric_limits<float>::quiet_NaN() : (a > b ? a : b); break;
      case 5: r = (std::isnan(a) || std::isnan(b)) ? std::numeric_limits<float>::quiet_NaN() : (a < b ? a : b); break;
      case 6: r = std::fmax(a, b); break;
      case 7: r = std::fmin(a, b); break;
      case 8: r = -(a * b); break;
      default: return false;
    }
    write_h(fp, rd, f32_to_fp16(r));
    m.pc += 4;
    return true;
  }

  // FCMP / FCMPE Hn, Hm|#0.0.
  if ((insn & 0xffe0fc00u) == 0x1ee02000u) {
    const bool cmp_zero = (insn & 0x08u) != 0;
    const float a = fp16_to_f32(read_h(fp, rn));
    const float b = cmp_zero ? 0.0f : fp16_to_f32(read_h(fp, rm));
    m.pstate = (m.pstate & ~0xf0000000ull) | fcmp_nzcv(a, b);
    m.pc += 4;
    return true;
  }

  // FCSEL Hd, Hn, Hm, cond.
  if ((insn & 0xffe00c00u) == 0x1ee00c00u) {
    const unsigned cond = (insn >> 12) & 0xfu;
    const uint16_t v = cond_holds(m.pstate, cond) ? read_h(fp, rn) : read_h(fp, rm);
    write_h(fp, rd, v);
    m.pc += 4;
    return true;
  }

  // FCCMP / FCCMPE Hn, Hm, #nzcv, cond.
  if ((insn & 0xffe00c00u) == 0x1ee00400u) {
    const unsigned cond = (insn >> 12) & 0xfu;
    const uint64_t nzcv = cond_holds(m.pstate, cond)
                              ? fcmp_nzcv(fp16_to_f32(read_h(fp, rn)), fp16_to_f32(read_h(fp, rm)))
                              : (static_cast<uint64_t>(insn & 0xfu) << 28);
    m.pstate = (m.pstate & ~0xf0000000ull) | nzcv;
    m.pc += 4;
    return true;
  }

  // FMADD / FMSUB / FNMADD / FNMSUB Hd, Hn, Hm, Ha.
  if ((insn & 0xffc00000u) == 0x1fc00000u) {
    const unsigned ra = (insn >> 10) & 31u;
    const bool o1 = (insn & (1u << 21)) != 0;
    const bool o0 = (insn & (1u << 15)) != 0;
    float a = fp16_to_f32(read_h(fp, rn));
    const float b = fp16_to_f32(read_h(fp, rm));
    float c = fp16_to_f32(read_h(fp, ra));
    if (o1 != o0) a = -a;
    if (o1) c = -c;
    write_h(fp, rd, f32_to_fp16(std::fmaf(a, b, c)));
    m.pc += 4;
    return true;
  }

  // FP16 <-> integer conversions and FMOV W/X <-> H.
  if ((insn & 0x7fe0fc00u) == 0x1ec00000u) {
    const bool sf = (insn >> 31) != 0;
    const unsigned rmode = (insn >> 19) & 3u;
    const unsigned opc = (insn >> 16) & 7u;
    if (rmode == 0 && opc == 6) {  // FMOV Wd/Xd, Hn
      if (rd != 31u) m.regs[rd] = read_h(fp, rn);
      m.pc += 4;
      return true;
    }
    if (rmode == 0 && opc == 7) {  // FMOV Hd, Wn/Xn
      const uint64_t val = rn == 31u ? 0ull : m.regs[rn];
      write_h(fp, rd, static_cast<uint16_t>(val & 0xffffu));
      m.pc += 4;
      return true;
    }
    if (rmode == 0 && (opc == 2 || opc == 3)) {  // SCVTF / UCVTF Hd, Wn/Xn
      const uint64_t raw = rn == 31u ? 0ull : m.regs[rn];
      float v = 0.0f;
      if (opc == 2) v = sf ? static_cast<float>(static_cast<int64_t>(raw)) : static_cast<float>(static_cast<int32_t>(raw));
      else v = sf ? static_cast<float>(raw) : static_cast<float>(static_cast<uint32_t>(raw));
      write_h(fp, rd, f32_to_fp16(v));
      m.pc += 4;
      return true;
    }
    if (opc == 0 || opc == 1 || (rmode == 0 && (opc == 4 || opc == 5))) {  // FCVT{N,P,M,Z,A}{S,U}
      const bool is_unsigned = (opc & 1u) != 0;
      float v = fp16_to_f32(read_h(fp, rn));
      if (std::isnan(v)) v = 0.0f;
      else if (opc == 4 || opc == 5) v = std::round(v);
      else if (rmode == 0) v = std::rint(v);
      else if (rmode == 1) v = std::ceil(v);
      else if (rmode == 2) v = std::floor(v);
      else v = std::trunc(v);
      uint64_t out = 0;
      if (is_unsigned) {
        if (v <= 0.0f) out = 0;
        else if (sf) out = v >= 18446744073709551616.0f ? UINT64_MAX : static_cast<uint64_t>(v);
        else out = v >= 4294967296.0f ? 0xffffffffull : static_cast<uint32_t>(v);
      } else if (sf) {
        if (v >= 9223372036854775808.0f) out = static_cast<uint64_t>(INT64_MAX);
        else if (v <= -9223372036854775808.0f) out = static_cast<uint64_t>(INT64_MIN);
        else out = static_cast<uint64_t>(static_cast<int64_t>(v));
      } else {
        if (v >= 2147483648.0f) out = static_cast<uint32_t>(INT32_MAX);
        else if (v <= -2147483648.0f) out = static_cast<uint32_t>(INT32_MIN);
        else out = static_cast<uint32_t>(static_cast<int32_t>(v));
      }
      if (rd != 31u) m.regs[rd] = out;
      m.pc += 4;
      return true;
    }
  }
  return false;
}

}  // namespace

bool emulates_address_pac() { return g_address_pac; }
bool emulates_generic_pac() { return g_generic_pac; }
const uint64_t* generic_key() { return g_generic_key.data(); }
void set_pacga_stubs(bool on) { g_pacga_stubs = on; }
void set_soft_pacga(bool on) { g_soft_pacga = on; }
bool pacga_stubs() { return (g_generic_pac || g_soft_pacga) && g_pacga_stubs; }

void init() {
  const unsigned long hwcap = getauxval(AT_HWCAP);
  g_jscvt = !(hwcap & HWCAP_JSCVT);
  g_address_pac = !(hwcap & HWCAP_PACA);
  g_generic_pac = !(hwcap & HWCAP_PACG);
  g_rcpc = !(hwcap & HWCAP_LRCPC);
  g_rcpc2 = !(hwcap & HWCAP_ILRCPC);
  g_sha3 = !(hwcap & HWCAP_SHA3);
  g_sha512 = !(hwcap & HWCAP_SHA512);
  g_dit = !(hwcap & HWCAP_DIT);
  g_sb = !(hwcap & HWCAP_SB);
  g_frintts = !(getauxval(AT_HWCAP2) & HWCAP2_FRINT);
  g_lse = !(hwcap & HWCAP_ATOMICS);
  g_crc32 = !(hwcap & HWCAP_CRC32);
#ifdef HWCAP_FLAGM
  g_flagm = !(hwcap & HWCAP_FLAGM);
#else
  g_flagm = !(hwcap & (1ul << 27));
#endif
#ifdef HWCAP_FPHP
  g_fphp = !(hwcap & HWCAP_FPHP);
#else
  g_fphp = !(hwcap & (1ul << 9));
#endif
  // (also where the processor has PACGA: the shared cache may ask for it all the same, see emulate())
  if (getrandom(g_generic_key.data(), sizeof g_generic_key, 0) != sizeof g_generic_key)
    fatal("cannot initialize software PACGA key");
  if (g_jscvt || g_address_pac || g_generic_pac || g_rcpc || g_rcpc2 || g_sha3 || g_sha512 || g_dit || g_sb || g_frintts || g_lse || g_crc32 || g_flagm || g_fphp)
    ILOG(kLoad, "software ARM64 instructions:%s%s%s%s%s%s%s%s%s%s%s%s%s%s", g_jscvt ? " JSCVT" : "",
         g_address_pac ? " address PAuth" : "", g_generic_pac ? " PACGA" : "",
         g_rcpc ? " RCpc" : "", g_rcpc2 ? " RCpc2" : "", g_sha3 ? " SHA3" : "", g_sha512 ? " SHA512" : "", g_dit ? " DIT" : "", g_sb ? " SB" : "",
         g_frintts ? " FRINTTS" : "", g_lse ? " LSE(experimental)" : "", g_crc32 ? " CRC32" : "", g_flagm ? " FlagM" : "", g_fphp ? " FP16" : "");
}

// The host lets a guest read these counters only where its kernel enables them at EL0 (CNTKCTL_EL1),
// and Android leaves the physical counter off: a guest that times its frames reads CNTPCT_EL0 and
// takes SIGILL. Both counters count the same ticks at the same rate, so the physical one answers
// with the virtual one's reading, and CNTFRQ_EL0 with the host's rate.
static uint64_t host_counter() {
  uint64_t v;
  asm volatile("isb; mrs %0, cntvct_el0" : "=r"(v));
  return v;
}

static uint64_t host_frequency() {
  uint64_t f;
  asm volatile("mrs %0, cntfrq_el0" : "=r"(f));
  return f;
}

void note_image(uint64_t header, uint64_t len) {
  Hold hold(g_ranges_lock);
  g_ranges.forget(header, header + len);
  plain_forms::each_code_section(header, len, [](uint64_t lo, uint64_t hi) { g_ranges.add(lo, hi); });
}

void note_copy(uint64_t src, uint64_t dst, uint64_t len) {
  Hold hold(g_ranges_lock);
  g_ranges.copy(src, dst, len);
}

void forget(uint64_t addr, uint64_t len) {
  Hold hold(g_ranges_lock);
  g_ranges.forget(addr, addr + len);
}

void reset_after_fork() { new (&g_ranges_lock) Lock(); }  // (the lock may be another thread's, not here)

void forget_all() {
  reset_after_fork();
  g_ranges.count = 0;
}

bool emulate(ucontext_t* uc) {
  auto& m = uc->uc_mcontext;
  uint32_t insn;
  if (!trap::copy_in(&insn, m.pc, sizeof insn)) return false;
  // Before the feature flags: a host that has all of JSCVT, PAuth and RCpc still traps these.
  const uint32_t op = insn & 0xffffffe0u;
  if (op == 0xd53be020u) {  // mrs xN, CNTPCT_EL0
    g_cntpct.store(true, std::memory_order_relaxed);
    if (rewrite_page(m.pc)) return true;
  }
  if (op == 0xd53be000u ||  // mrs xN, CNTFRQ_EL0
      op == 0xd53be020u ||  // mrs xN, CNTPCT_EL0
      op == 0xd53be040u) {  // mrs xN, CNTVCT_EL0
    const unsigned rt = insn & 31;
    if (rt != 31) m.regs[rt] = op == 0xd53be000u ? host_frequency() : host_counter();
    m.pc += 4;
    return true;
  }
  // PACGA where fwprep found the host's cores to disagree on it: UDF #(1<<15 | m<<10 | n<<5 | d), in
  // the shared cache alone (tools/fwprep/cache.go: Options.SoftPacga).
  if (pacga::is_soft_pacga(insn) && m.pc >= vm::kSharedRegionBase && m.pc < vm::kAllocHint) {
    const uint64_t site = m.pc;
    generic_pac(m, (insn >> 10) & 31, (insn >> 5) & 31, insn & 31);
    if (pacga_stubs()) loader::patch_pacga(site, insn);
    return true;
  }
  // Another thread may have rewritten a shared-cache PACGA or SoftPacga UDF to its stub after this thread trapped.
  if (pacga_stubs() && loader::is_pacga_branch(m.pc, insn)) return true;
  // DIT (Armv8.4) only bounds the timing of data-processing instructions, not their results:
  // corecrypto's timingsafe_enable_if_supported and _restore set and clear it around every digest,
  // without asking first, as every Apple Silicon core has it. Without it, DIT reads as clear and a
  // write does nothing. SB, which follows the write, is an ISB's stronger cousin; the return from
  // this signal is a context synchronization already.
  if (g_dit && (op == 0xd53b42a0u ||                 // mrs xN, DIT
                op == 0xd51b42a0u ||                 // msr DIT, xN
                (insn & 0xfffff0ffu) == 0xd503405fu)) {  // msr DIT, #imm
    if (op == 0xd53b42a0u && (insn & 31) != 31) m.regs[insn & 31] = 0;
    m.pc += 4;
    return true;
  }
  if (g_sb && insn == 0xd50330ffu) {  // sb
    m.pc += 4;
    return true;
  }
  if (g_frintts && (insn & 0xffbe7c00u) == 0x1e284000u)  // FRINT{32,64}{Z,X} Sd/Dd
    return frintts(m, insn);
  if (g_lse && lse_atomic(m, insn)) return true;
  if (g_crc32 && (insn & 0x7fe0e000u) == 0x1ac04000u && crc32(m, insn)) return true;
  if (g_flagm && flagm(m, insn)) return true;
  if (g_fphp && fp16_scalar(m, insn)) return true;
  if (!g_jscvt && !g_address_pac && !g_generic_pac && !g_rcpc && !g_rcpc2 && !g_sha3 && !g_sha512) return false;
  if (plain_forms::plain_form(insn, lacks()) && rewrite_page(m.pc)) return true;
  if (g_jscvt && (insn & 0xfffffc00u) == 0x1e7e0000u)
    return jscvt(m, insn);
  if ((g_sha3 || g_sha512) && (insn & 0xff000000u) == 0xce000000u)
    return sha3(m, insn);
  if (g_generic_pac && pacga::is_pacga(insn)) {
    const unsigned rd = insn & 31;
    const unsigned rn = (insn >> 5) & 31;
    const unsigned rm = (insn >> 16) & 31;
    if (rd != 31) m.regs[rd] = generic_code(rn == 31 ? 0 : m.regs[rn], rm == 31 ? m.sp : m.regs[rm]);
    // This one is done; the next run at this site takes a stub instead, where it can.
    if (pacga_stubs()) loader::patch_pacga(m.pc, insn);
    m.pc += 4;
    return true;
  }
  if (g_rcpc && (insn & 0x3ffffc00u) == 0x38bfc000u)
    return ldapr(m, insn);
  if (g_rcpc2 && (insn & 0x3f200c00u) == 0x19000000u)
    return rcpc2(m, insn);
  if (g_address_pac && address_pac(m, insn)) return true;
  return rewritten_meanwhile(m.pc);
}

}  // namespace idroid::isa_compat

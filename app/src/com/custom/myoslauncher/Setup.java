// SPDX-License-Identifier: GPL-3.0-or-later

package com.custom.myoslauncher;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.StatFs;
import android.provider.Settings;
import android.system.ErrnoException;
import android.system.Os;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What the first-run guide (SetupActivity) checks, and what it remembers: whether this
 * device can run iOS at all, whether Android would stop iOS's processes, and whether the
 * guide has been gone through.
 */
final class Setup {
    private static final String PREFS = "setup";
    private static final String DONE = "done", PHANTOM_ADB = "phantom-adb",
            BATTERY_PROMPT_DISMISSED = "battery-prompt-dismissed";

    /**
     * Free storage the whole installation needs, measured where the firmware goes: the
     * download, the images it holds and the files unpacked from them, at the most at once.
     */
    static long storageNeededWhole(Context c) {
        return Device.current(c).storageNeeded;
    }

    /** From an IPSW already on the phone: the same, less the download, which is read in place. */
    static long storageNeededLocal(Context c) {
        return storageNeededWhole(c) - FirmwareDownload.total(c);
    }

    /** Required CPU features for native execution; LSE atomics use an experimental software fallback when missing. */
    private static final String[] CPU_REQUIRED = {};
    /** Experimental software trap fallback (slow on ARMv8.0 CPUs without LSE). */
    private static final String[] CPU_EXPERIMENTAL = {"atomics"};
    /** Those it can do without: rewritten in the shared cache, the rest done in software. */
    private static final String[] CPU_EMULATED = {"lrcpc", "jscvt", "paca", "pacg", "sha3"};

    private Setup() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static File macGuideSeenFile(Context c) {
        return new File(Kernel.home(c), "mac-guide-seen");
    }

    /** True on the first launch of a newly installed macOS root until its login instructions are shown. */
    static boolean needsMacGuide(Context c) {
        return Device.current(c) == Device.MAC && Kernel.hasFirmware(c) && !macGuideSeenFile(c).exists();
    }

    /**
     * Should the app open the guide instead of booting? Not where a computer set the device
     * up (scripts/demo.sh, which leaves `setup-by-script` beside the root): it did what the
     * guide does, and the scripts that open the app expect iOS.
     */
    static boolean needed(Context c) {
        if (!Kernel.hasFirmware(c)) return true;
        if (new File(Kernel.home(c), "setup-by-script").exists()) return false;
        if (needsMacGuide(c)) return true;
        return !prefs(c).getBoolean(DONE, false);
    }

    static void markDone(Context c) {
        prefs(c).edit().putBoolean(DONE, true).apply();
        if (Device.current(c) == Device.MAC) {
            try {
                macGuideSeenFile(c).createNewFile();
            } catch (IOException ignored) { }
        }
    }

    /**
     * The first boot of a Data volume builds the LaunchServices database and Home Screen
     * layout. SpringBoard writes IconState.plist once it reaches the Home Screen.
     */
    static boolean firstBoot(Context c) {
        if (!Device.current(c).ios()) return false;  // no SpringBoard, and no such wait
        return !new File(Kernel.home(c), "root/private/var/mobile/Library/SpringBoard/IconState.plist").exists();
    }

    // ---- the device ----

    static final class CpuCheck {
        /** null where every required feature is there; else the missing ones, or "" for a processor not 64-bit ARM. */
        final String missingRequired;
        /** The features done without, or null. */
        final String emulated;
        /** Missing features using experimental slow software fallback (e.g. LSE atomics), or null. */
        final String experimental;
        /** Whether key control is needed. Null if the CPU features could not be read. */
        final Boolean pauth;

        CpuCheck(String missingRequired, String emulated, String experimental, Boolean pauth) {
            this.missingRequired = missingRequired;
            this.emulated = emulated;
            this.experimental = experimental;
            this.pauth = pauth;
        }
    }

    static CpuCheck checkCpu() {
        boolean arm64 = false;
        for (String abi : Build.SUPPORTED_64_BIT_ABIS) arm64 |= abi.equals("arm64-v8a");
        if (!arm64) return new CpuCheck("", null, null, true);
        List<String> have = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            for (String line; (line = r.readLine()) != null; ) {
                if (!line.startsWith("Features")) continue;
                for (String f : line.substring(line.indexOf(':') + 1).trim().split("\\s+")) have.add(f);
                break;
            }
        } catch (IOException e) {
            return new CpuCheck(null, null, null, null);  // unknown: do not assume PAuth
        }
        if (have.isEmpty()) return new CpuCheck(null, null, null, null);
        return new CpuCheck(missingFeatures(have, CPU_REQUIRED), missingFeatures(have, CPU_EMULATED),
                missingFeatures(have, CPU_EXPERIMENTAL), have.contains("paca"));
    }

    private static String missingFeatures(List<String> have, String[] features) {
        StringBuilder missing = new StringBuilder();
        for (String f : features)
            if (!have.contains(f)) missing.append(missing.length() > 0 ? ", " : "").append(f);
        return missing.length() > 0 ? missing.toString() : null;
    }

    static String kernelRelease() {
        return Os.uname().release;
    }

    /**
     * Without PAuth, ikernel's guest reservation falls back when MAP_FIXED_NOREPLACE is absent
     * (Linux 4.4+) and pidfds/openat2/MADV_POPULATE_READ are already optional. CPUs with PAuth
     * still require kernel PAC key control (Linux 5.13+, or Android 5.10 GKI backport).
     */
    static String kernelMinVersion(Boolean pauth) {
        return Boolean.FALSE.equals(pauth) ? "4.4" : "5.13";
    }

    static boolean kernelOk(Boolean pauth) {
        if (Boolean.FALSE.equals(pauth)) return kernelVersionOk(kernelRelease(), 4, 4);
        // 5.13+, or a kernel with the prctl backported (Android 5.10 GKI). No key is
        // selected, so this process's key state does not change.
        try {
            Os.prctl(60 /* PR_PAC_SET_ENABLED_KEYS */, 0, 0, 0, 0);
            return true;
        } catch (ErrnoException e) {
            // Where the features could not be read, a failed probe is not proof of a PAuth
            // CPU: a non-PAuth 5.13 kernel passes this probe with EINVAL too. Keep the
            // version fallback there; a known-PAuth CPU with no prctl is a real failure.
            return pauth == null && kernelVersionOk(kernelRelease(), 5, 13);
        }
    }

    static boolean kernelVersionOk(String release, int minMajor, int minMinor) {
        String[] v = release.split("[.-]");
        try {
            int major = Integer.parseInt(v[0]), minor = Integer.parseInt(v[1]);
            return major > minMajor || (major == minMajor && minor >= minMinor);
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** True when the kernel is older than 5.13 (for example 5.10 GKI with backported PAC). */
    static boolean isKernelBelow513(String release) {
        return !kernelVersionOk(release, 5, 13);
    }

    /** True when the kernel is older than 4.19 (uses MAP_FIXED_NOREPLACE compatibility fallback). */
    static boolean isKernelBelow419(String release) {
        return !kernelVersionOk(release, 4, 19);
    }

    /** Primary ABI check: arm64-v8a is required to run guest iOS binaries natively. */
    static String primaryArm64Abi() {
        for (String abi : Build.SUPPORTED_64_BIT_ABIS) {
            if ("arm64-v8a".equals(abi)) return abi;
        }
        return Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "unknown";
    }

    static boolean hasArm64Abi() {
        for (String abi : Build.SUPPORTED_64_BIT_ABIS) {
            if ("arm64-v8a".equals(abi)) return true;
        }
        return false;
    }

    /** Readable GPU vendor / Vulkan hardware summary for the first-launch onboarding check. */
    static String gpuHardwareSummary(Context c) {
        String vulkanHw = property("ro.hardware.vulkan");
        String soc = property("ro.soc.model");
        if (soc == null || soc.isEmpty()) soc = Build.HARDWARE;
        android.content.pm.PackageManager pm = c.getPackageManager();
        boolean hasVulkan = pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_VULKAN_HARDWARE_VERSION);
        StringBuilder sb = new StringBuilder();
        if (vulkanHw != null && !vulkanHw.isEmpty()) sb.append(vulkanHw);
        else sb.append("unknown");
        if (soc != null && !soc.isEmpty()) sb.append(" (").append(soc).append(")");
        sb.append(hasVulkan ? " · Vulkan supported" : " · No Vulkan feature");
        return sb.toString();
    }

    /** Storage breakdown numbers in bytes for the selected device's firmware setup. */
    static final class StorageBreakdown {
        final long downloadBytes;
        final long unpackedReserveBytes;
        final long recommendedTotalBytes;
        final long freeBytes;

        StorageBreakdown(long downloadBytes, long unpackedReserveBytes, long recommendedTotalBytes, long freeBytes) {
            this.downloadBytes = downloadBytes;
            this.unpackedReserveBytes = unpackedReserveBytes;
            this.recommendedTotalBytes = recommendedTotalBytes;
            this.freeBytes = freeBytes;
        }
    }

    static StorageBreakdown storageBreakdown(Context c) {
        Device d = Device.current(c);
        long download = FirmwareDownload.total(c);
        long total = d.storageNeeded;
        long reserve = Math.max(0L, total - download);
        return new StorageBreakdown(download, reserve, total, freeStorage(c));
    }

    /** Ensures default screen pinning preference is explicitly saved on onboarding completion. */
    static void ensureDefaultScreenPin(Context c) {
        SharedPreferences panel = c.getSharedPreferences("panel", Context.MODE_PRIVATE);
        if (!panel.contains(MainActivity.PIN_SCREEN)) {
            panel.edit().putBoolean(MainActivity.PIN_SCREEN, true).apply();
        }
    }

    static long totalMemory(Context c) {
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(m);
        return m.totalMem;
    }

    static long freeStorage(Context c) {
        return new StatFs(Kernel.home(c).getPath()).getAvailableBytes();
    }

    /**
     * Free storage still needed to download and install the firmware: storageNeededWhole less
     * what is already in the firmware directory, floored at storageNeededLocal for unpacking.
     */
    static long storageNeeded(Context c) {
        long have = Math.max(0L, Math.min(FirmwareDownload.have(c), FirmwareDownload.total(c)));
        return storageNeededWhole(c) - have;
    }

    /** What a download that waits for Wi-Fi says: after Pause the guide's button is Download while nothing is saved. */
    static String waitingForWifi(Context c) {
        return c.getString(R.string.firmware_waiting_wifi, c.getString(
                FirmwareDownload.have(c) > 0 ? R.string.firmware_resume : R.string.firmware_download));
    }

    /** For testing the guide on a device without the room: a file `setup-ignore-space` beside the root. */
    static boolean storageOk(Context c) {
        return storageOk(c, storageNeeded(c));
    }

    /** Room to install from an IPSW on the phone (storageNeededLocal). */
    static boolean storageOkLocal(Context c) {
        return storageOk(c, storageNeededLocal(c));
    }

    private static boolean storageOk(Context c, long needed) {
        return Kernel.hasFirmware(c) || freeStorage(c) >= needed
                || new File(Kernel.home(c), "setup-ignore-space").exists();
    }

    // ---- what would stop iOS ----

    enum Phantom {
        /** Android before 12: no limit. */
        NONE,
        /** The limit's monitor is off (Developer options, or `settings put`). */
        OFF,
        /** Android 12: the user lifted the limit with ADB (device_config, which an app cannot read). */
        ADB,
        ON
    }

    /**
     * Android 12 on stops an app's child processes beyond 32 ("phantom processes"), while its
     * feature flag settings_enable_monitor_phantom_procs is on. The flag is read as Android's
     * FeatureFlagUtils reads it: the global setting, else the property Developer options'
     * switch ("Disable child process restrictions", Android 14) writes, else on. The limit
     * itself (device_config activity_manager max_phantom_processes, what scripts/demo.sh
     * raises) cannot be read by an app: on Android 12 the user tells (PhantomGuide.computerOnly).
     */
    static Phantom phantom(Context c) {
        if (Build.VERSION.SDK_INT < 31) return Phantom.NONE;
        final String flag = "settings_enable_monitor_phantom_procs";
        String v = null;
        try {
            v = Settings.Global.getString(c.getContentResolver(), flag);
        } catch (RuntimeException e) {
            // not readable by this app
        }
        if (v == null || v.isEmpty()) v = property("persist.sys.fflag.override." + flag);
        if (!flagOn(v)) return Phantom.OFF;
        return PhantomGuide.computerOnly(Build.VERSION.SDK_INT) && prefs(c).getBoolean(PHANTOM_ADB, false)
                ? Phantom.ADB : Phantom.ON;
    }

    /**
     * A feature flag as Android's FeatureFlagUtils reads it: set, it is on only if it says
     * "true" (any case); unset, it is the flag's default, and the phantom monitor's is on.
     * So "0" - which some ROMs' settings and ADB recipes write - is off, as Android takes it.
     */
    private static boolean flagOn(String v) {
        return v == null || v.isEmpty() || Boolean.parseBoolean(v);
    }

    static void phantomLiftedWithAdb(Context c) {
        prefs(c).edit().putBoolean(PHANTOM_ADB, true).apply();
    }

    /** Clears the unverified ADB confirmation after a suspected phantom-process kill. */
    static void clearPhantomAdb(Context c) {
        if (prefs(c).getBoolean(PHANTOM_ADB, false))
            prefs(c).edit().remove(PHANTOM_ADB).apply();
    }

    /** Short English summary of the child-process limit state for device.txt and exit logs. */
    static String phantomSummary(Context c) {
        return phantomSummary(phantom(c));
    }

    static String phantomSummary(Phantom p) {
        switch (p) {
            case NONE: return "not needed";
            case OFF: return "lifted (monitor off)";
            case ADB: return "ADB confirmed (monitor on)";
            default: return "monitor on";
        }
    }

    /** What the user runs on a computer to lift the limit (scripts/demo.sh does the same). */
    static final String PHANTOM_ADB_COMMANDS =
            "adb shell device_config set_sync_disabled_for_tests persistent\n"
            + "adb shell device_config put activity_manager max_phantom_processes 2147483647\n"
            + "adb shell settings put global settings_enable_monitor_phantom_procs false";

    /** Developer options are on (the switch to lift the limit is among them). */
    static boolean developerOptions(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0;
    }

    static boolean batteryUnrestricted(Context c) {
        return c.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(c.getPackageName());
    }

    /** Opens Android's battery-optimization exemption dialog, falling back to its settings list. */
    static void requestBatteryUnrestricted(Activity a) {
        try {
            a.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + a.getPackageName())));
            return;
        } catch (RuntimeException ignored) { }
        try {
            a.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            return;
        } catch (RuntimeException ignored) { }
        try {
            a.startActivity(new Intent(Settings.ACTION_SETTINGS));
        } catch (RuntimeException ignored) { }
    }

    static boolean shouldPromptBatteryOnLaunch(Context c) {
        SharedPreferences p = prefs(c);
        boolean unrestricted = batteryUnrestricted(c);
        boolean dismissed = p.getBoolean(BATTERY_PROMPT_DISMISSED, false);
        boolean setupByScript = new File(Kernel.home(c), "setup-by-script").exists();
        BatteryPrompt.LaunchDecision decision = BatteryPrompt.onLaunch(
                unrestricted, dismissed, setupByScript, WatchActivity.companion);
        if (decision.clearDismissed) {
            p.edit().remove(BATTERY_PROMPT_DISMISSED).apply();
        }
        return decision.showPrompt;
    }

    static void dismissBatteryPrompt(Context c) {
        prefs(c).edit().putBoolean(BATTERY_PROMPT_DISMISSED, true).apply();
    }

    private static String property(String name) {
        try {
            Process p = new ProcessBuilder("/system/bin/getprop", name).redirectErrorStream(true).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line = r.readLine();
                return line == null ? null : line.trim();
            } finally {
                p.destroy();
            }
        } catch (IOException e) {
            return null;
        }
    }

    // ---- words ----

    /** In decimal units, as Android's own storage settings count. */
    static String bytes(long n) {
        if (n >= 1_000_000_000L) return String.format(Locale.ROOT, "%.1f GB", n / 1e9);
        if (n >= 1_000_000L) return String.format(Locale.ROOT, "%.0f MB", n / 1e6);
        return String.format(Locale.ROOT, "%.0f KB", n / 1e3);
    }

    /** Words for "about … left": in whole minutes, one at least. */
    static String duration(Context c, long seconds) {
        long minutes = Math.max(1, (seconds + 59) / 60);
        if (minutes < 60) return c.getString(R.string.minutes, (int) minutes);
        return c.getString(R.string.hours_minutes, (int) (minutes / 60), (int) (minutes % 60));
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later

package com.custom.myoslauncher

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface

/**
 * Reusable picker that asks the user which installed iOS system (`iOS 27.2.1`, `iOS 18.7.2`,
 * or `iPadOS 27.2.1`) should receive an app (`.ipa`) or wallpaper (`.tendies` / PNG).
 *
 * When only one compatible system is installed, selects it immediately without prompting.
 */
internal object TargetOsPicker {
    /** Installed systems matching the operation (`forIpa = true` includes tvOS). */
    @JvmStatic
    @JvmName("installedTargets")
    internal fun installedTargets(c: Context, forIpa: Boolean): List<Device> =
        Device.values().filter { d ->
            d.installed(c) && (if (forIpa) d.supportsIpa() else d.ios())
        }

    /**
     * Prompts the user to pick a target OS when 2+ compatible systems are installed.
     * Calls [onPicked] on the UI thread with the chosen [Device], or [onCancel] if dismissed.
     */
    @JvmStatic
    @JvmOverloads
    internal fun pick(
        activity: Activity,
        title: String,
        forIpa: Boolean,
        onPicked: (Device) -> Unit,
        onCancel: (() -> Unit)? = null,
    ) {
        val targets = installedTargets(activity, forIpa)
        if (targets.isEmpty()) {
            onCancel?.invoke()
            return
        }
        if (targets.size == 1) {
            onPicked(targets[0])
            return
        }
        val labels = targets.map { d ->
            val extra = when {
                forIpa && d == Device.PHONE_18 -> " (queues; in-guest daemon is iOS 27)"
                d == Device.PHONE_18 -> " · iPhone XR"
                d == Device.PHONE -> " · iPhone 14"
                d == Device.PAD -> " · iPad mini"
                else -> " · ${d.name}"
            }
            "${d.system} ${d.version}$extra"
        }.toTypedArray()

        var picked = false
        val dialog = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setItems(labels) { _: DialogInterface, which: Int ->
                picked = true
                onPicked(targets[which])
            }
            .setNegativeButton(android.R.string.cancel) { _: DialogInterface, _: Int -> }
            .setOnDismissListener {
                if (!picked) onCancel?.invoke()
            }
            .create()
        dialog.show()
    }

    /** Java-friendly callback interface for `InstallActivity`. */
    internal fun interface Callback {
        fun onResult(device: Device?)
    }

    @JvmStatic
    @JvmName("pickJava")
    internal fun pickJava(activity: Activity, title: String, forIpa: Boolean, cb: Callback) {
        pick(activity, title, forIpa, { cb.onResult(it) }, { cb.onResult(null) })
    }
}

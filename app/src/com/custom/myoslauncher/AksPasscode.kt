// SPDX-License-Identifier: GPL-3.0-or-later

package com.custom.myoslauncher

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.system.Os
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.concurrent.thread

/**
 * Manages the software-only AppleKeyStore passcode file (`<device.home>/aks.passcode`, mode 0600)
 * read by `ikernel` (`kernel/aks_passcode.h`).
 *
 * Binary layout (60 bytes, little-endian):
 *   u32 magic = 0x4b504449 ('IDPK')
 *   u32 version = 1
 *   u32 iterations = 50000
 *   u8[16] salt
 *   u8[32] verifier = PBKDF2-HMAC-SHA512(pin_utf8, salt, iterations, 32 bytes)
 *
 * Note: Software-only PIN state inside `ikernel`. Does NOT provide Apple SEP hardware isolation
 * or TrueDepth Face ID biometrics. Deleting `aks.passcode` immediately resets the state back to
 * unlocked/no-passcode on next boot.
 */
internal object AksPasscode {
    private const val MAGIC = 0x4b504449
    private const val VERSION = 1
    private const val DEFAULT_ITERATIONS = 50_000
    private const val SALT_SIZE = 16
    private const val VERIFIER_SIZE = 32
    private const val FILE_SIZE = 12 + SALT_SIZE + VERIFIER_SIZE // 60
    const val MIN_LEN = 4
    const val MAX_LEN = 64

    fun file(c: Context, device: Device): File = File(device.home(c), "aks.passcode")

    fun exists(c: Context, device: Device): Boolean = file(c, device).isFile

    /** Derives the 32-byte RFC 8018 PBKDF2-HMAC-SHA512 verifier matching `kernel/aks_crypto.h`. */
    private fun derive(secret: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(secret.toCharArray(), salt, iterations, VERIFIER_SIZE * 8)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** Atomically writes a 60-byte `aks.passcode` record with mode `0600`. */
    fun save(c: Context, device: Device, pin: String): Boolean {
        if (pin.length < MIN_LEN || pin.length > MAX_LEN) return false
        val target = file(c, device)
        val parent = target.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs()) return false
        val salt = ByteArray(SALT_SIZE)
        SecureRandom().nextBytes(salt)
        val verifier = derive(pin, salt, DEFAULT_ITERATIONS)
        val buf = ByteBuffer.allocate(FILE_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(MAGIC)
            .putInt(VERSION)
            .putInt(DEFAULT_ITERATIONS)
            .put(salt)
            .put(verifier)
            .array()
        verifier.fill(0)
        val tmp = File(parent, "aks.passcode.tmp")
        return try {
            FileOutputStream(tmp).use { out ->
                out.write(buf)
                out.fd.sync()
            }
            try { Os.chmod(tmp.absolutePath, 384 /* 0600 */) } catch (_: Exception) { }
            val ok = tmp.renameTo(target)
            if (!ok) tmp.delete()
            ok
        } catch (_: Exception) {
            tmp.delete()
            false
        } finally {
            buf.fill(0)
        }
    }

    /** Constant-time verification of [pin] against the saved `aks.passcode` record. */
    fun verify(c: Context, device: Device, pin: String): Boolean {
        val f = file(c, device)
        if (!f.isFile || f.length() != FILE_SIZE.toLong()) return false
        val raw = try { f.readBytes() } catch (_: Exception) { return false }
        if (raw.size != FILE_SIZE) return false
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.int
        val version = bb.int
        val iterations = bb.int
        if (magic != MAGIC || version != VERSION || iterations < 1 || iterations > 2_000_000) return false
        val salt = ByteArray(SALT_SIZE)
        val expected = ByteArray(VERIFIER_SIZE)
        bb.get(salt)
        bb.get(expected)
        val actual = try {
            derive(pin, salt, iterations)
        } catch (_: Exception) {
            return false
        }
        val match = MessageDigest.isEqual(actual, expected)
        actual.fill(0)
        expected.fill(0)
        raw.fill(0)
        return match
    }

    fun clear(c: Context, device: Device): Boolean {
        val f = file(c, device)
        return !f.exists() || f.delete()
    }

    /** Opens a clean management dialog for the chosen OS's software-only passcode. */
    fun showManageDialog(activity: Activity, target: Device, onChanged: () -> Unit) {
        val hasPin = exists(activity, target)
        val title = "${target.system} ${target.version} Software Passcode"
        val items = if (hasPin) {
            arrayOf("Change Software PIN", "Test / Verify PIN", "Remove / Reset PIN")
        } else {
            arrayOf("Set Software PIN (4–12 digits)")
        }
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setItems(items) { _, which ->
                when {
                    !hasPin || which == 0 -> showSetDialog(activity, target, onChanged)
                    which == 1 -> showVerifyDialog(activity, target)
                    which == 2 -> confirmReset(activity, target, onChanged)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pinInput(activity: Activity, hintText: String): EditText = EditText(activity).apply {
        hint = hintText
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        filters = arrayOf(InputFilter.LengthFilter(12))
        setSingleLine(true)
    }

    private fun showSetDialog(activity: Activity, target: Device, onChanged: () -> Unit) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val first = pinInput(activity, "Enter 4–12 digit PIN")
        val second = pinInput(activity, "Confirm PIN")
        box.addView(first)
        box.addView(second)
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Set ${target.system} ${target.version} Software PIN")
            .setMessage(
                "Saves a salted PBKDF2-HMAC-SHA512 verifier to aks.passcode outside iOS. " +
                    "Applies on next boot and tells ikernel's AppleKeyStore a software PIN is enabled. " +
                    "This does NOT provide Apple SEP or Face ID.",
            )
            .setView(box)
            .setPositiveButton("Save PIN") { _, _ ->
                val p1 = first.text.toString()
                val p2 = second.text.toString()
                when {
                    p1.length < MIN_LEN ->
                        Toast.makeText(activity, "PIN must be at least 4 digits", Toast.LENGTH_SHORT).show()
                    p1 != p2 ->
                        Toast.makeText(activity, "PINs do not match", Toast.LENGTH_SHORT).show()
                    else -> {
                        val app = activity.applicationContext
                        Toast.makeText(activity, "Saving software PIN…", Toast.LENGTH_SHORT).show()
                        thread(name = "aks-pin-save") {
                            val ok = save(app, target, p1)
                            activity.runOnUiThread {
                                Toast.makeText(
                                    activity,
                                    if (ok) "Saved for ${target.system} ${target.version} (restart iOS to apply)"
                                    else "Could not save aks.passcode",
                                    Toast.LENGTH_LONG,
                                ).show()
                                if (ok) onChanged()
                            }
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showVerifyDialog(activity: Activity, target: Device) {
        val input = pinInput(activity, "Enter saved PIN to test")
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Verify ${target.system} ${target.version} PIN")
            .setView(input)
            .setPositiveButton("Verify") { _, _ ->
                val pin = input.text.toString()
                val app = activity.applicationContext
                thread(name = "aks-pin-verify") {
                    val ok = verify(app, target, pin)
                    activity.runOnUiThread {
                        Toast.makeText(
                            activity,
                            if (ok) "PIN matches saved aks.passcode verifier" else "Incorrect PIN",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmReset(activity: Activity, target: Device, onChanged: () -> Unit) {
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Remove ${target.system} ${target.version} Software PIN?")
            .setMessage("Deletes aks.passcode so ${target.system} ${target.version} boots unlocked on next restart.")
            .setPositiveButton("Remove") { _, _ ->
                val ok = clear(activity, target)
                Toast.makeText(
                    activity,
                    if (ok) "Software PIN removed (restart iOS to apply)" else "Could not remove aks.passcode",
                    Toast.LENGTH_LONG,
                ).show()
                if (ok) onChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}

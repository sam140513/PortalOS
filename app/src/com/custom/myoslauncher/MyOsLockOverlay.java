// SPDX-License-Identifier: GPL-3.0-or-later

package com.custom.myoslauncher;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Local Android-side Lock Screen Overlay with a simulated Face ID scan animation and an
 * optional salted SHA-256 4-digit app passcode (plus optional Android credential fallback).
 *
 * Explicitly local/visual: Android phones lack Apple's TrueDepth IR hardware and Secure
 * Enclave, so this does NOT implement Apple Face ID or an iOS guest keybag passcode.
 */
final class MyOsLockOverlay extends FrameLayout {
    static final String PREFS = "myos_lock";
    static final String KEY_MODE = "mode";
    private static final String KEY_SALT = "pin_salt";
    private static final String KEY_HASH = "pin_hash";
    static final int REQ_DEVICE_CREDENTIAL = 9142;

    static final int MODE_OFF = 0;
    static final int MODE_FACE_ANIM = 1;
    static final int MODE_PASSCODE = 2;

    private final Activity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final FaceScanView scanView;
    private final TextView statusText;
    private final LinearLayout dotsRow;
    private final View keypadContainer;
    private final View[] dots = new View[4];
    private final StringBuilder entered = new StringBuilder();
    private boolean unlocked;
    private boolean showingPasscode;

    MyOsLockOverlay(Activity activity) {
        super(activity);
        this.activity = activity;
        setBackgroundColor(0xF2070A12);
        setClickable(true);
        setFocusable(true);
        setVisibility(GONE);

        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        int padH = dp(28);
        col.setPadding(padH, dp(56), padH, dp(36));

        // Time & date header
        TextView clock = new TextView(activity);
        clock.setText(new SimpleDateFormat("h:mm", Locale.getDefault()).format(new Date()));
        clock.setTextColor(Color.WHITE);
        clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 64);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        clock.setGravity(Gravity.CENTER);
        col.addView(clock);

        TextView date = new TextView(activity);
        date.setText(new SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(new Date()));
        date.setTextColor(0xCCFFFFFF);
        date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        date.setGravity(Gravity.CENTER);
        col.addView(date, lpWrap(0, dp(2), 0, dp(26)));

        // Animated geometric Face ID scanner ring
        scanView = new FaceScanView(activity);
        col.addView(scanView, new LinearLayout.LayoutParams(dp(92), dp(92)));

        statusText = new TextView(activity);
        statusText.setTextColor(0xE6FFFFFF);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        statusText.setGravity(Gravity.CENTER);
        col.addView(statusText, lpWrap(0, dp(14), 0, dp(4)));

        TextView disclaimer = new TextView(activity);
        disclaimer.setText(R.string.lock_overlay_subtitle);
        disclaimer.setTextColor(0x88FFFFFF);
        disclaimer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        disclaimer.setGravity(Gravity.CENTER);
        col.addView(disclaimer, lpWrap(0, 0, 0, dp(20)));

        // 4-dot passcode indicator
        dotsRow = new LinearLayout(activity);
        dotsRow.setOrientation(LinearLayout.HORIZONTAL);
        dotsRow.setGravity(Gravity.CENTER);
        for (int i = 0; i < 4; i++) {
            View dot = new View(activity);
            dots[i] = dot;
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(14), dp(14));
            dlp.setMargins(dp(10), 0, dp(10), 0);
            dotsRow.addView(dot, dlp);
        }
        updateDots();
        col.addView(dotsRow, lpWrap(0, dp(4), 0, dp(22)));

        // Numeric keypad
        LinearLayout keypadWrap = new LinearLayout(activity);
        keypadWrap.setOrientation(LinearLayout.VERTICAL);
        keypadWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        GridLayout grid = new GridLayout(activity);
        grid.setColumnCount(3);
        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "ID", "0", "⌫"};
        int btnSize = dp(74);
        int margin = dp(10);
        for (String key : keys) {
            TextView btn = new TextView(activity);
            btn.setText(key);
            btn.setGravity(Gravity.CENTER);
            btn.setTextColor(Color.WHITE);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, "ID".equals(key) ? 16 : 26);
            btn.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor("ID".equals(key) || "⌫".equals(key) ? 0x00FFFFFF : 0x26FFFFFF);
            btn.setBackground(bg);
            btn.setOnClickListener(v -> onKey(key));
            GridLayout.LayoutParams glp = new GridLayout.LayoutParams();
            glp.width = btnSize;
            glp.height = btnSize;
            glp.setMargins(margin, margin, margin, margin);
            grid.addView(btn, glp);
        }
        keypadWrap.addView(grid);
        keypadContainer = keypadWrap;
        col.addView(keypadWrap, lpWrap(0, 0, 0, 0));

        // Optional Android system credential unlock fallback
        TextView sysUnlock = new TextView(activity);
        sysUnlock.setText(R.string.lock_overlay_use_android);
        sysUnlock.setTextColor(0xFF60A5FA);
        sysUnlock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        sysUnlock.setPadding(dp(16), dp(12), dp(16), dp(12));
        sysUnlock.setOnClickListener(v -> launchAndroidCredential());
        col.addView(sysUnlock, lpWrap(0, dp(10), 0, 0));

        // Tap-to-scan shortcut in Face ID Animation mode
        scanView.setOnClickListener(v -> {
            if (!showingPasscode) playFaceAnimUnlock();
            else launchAndroidCredential();
        });

        LayoutParams rootLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        addView(col, rootLp);
    }

    static int mode(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        int m = p.getInt(KEY_MODE, MODE_OFF);
        if (m == MODE_PASSCODE && !hasPin(c)) return MODE_FACE_ANIM;
        return m;
    }

    static void setMode(Context c, int mode) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_MODE, mode).apply();
    }

    static boolean hasPin(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return p.contains(KEY_SALT) && p.contains(KEY_HASH);
    }

    static void setPin(Context c, String pin) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        String saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP);
        String hash = sha256(salt, pin);
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_SALT, saltB64)
                .putString(KEY_HASH, hash)
                .putInt(KEY_MODE, MODE_PASSCODE)
                .apply();
    }

    static void clearPin(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_SALT)
                .remove(KEY_HASH)
                .putInt(KEY_MODE, MODE_OFF)
                .apply();
    }

    static boolean verifyPin(Context c, String pin) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String saltB64 = p.getString(KEY_SALT, null);
        String expected = p.getString(KEY_HASH, null);
        if (saltB64 == null || expected == null) return false;
        byte[] salt = Base64.decode(saltB64, Base64.NO_WRAP);
        return expected.equals(sha256(salt, pin));
    }

    private static String sha256(byte[] salt, String pin) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt);
            md.update(pin.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(md.digest(), Base64.NO_WRAP);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    void lockAndShow() {
        int m = mode(activity);
        if (m == MODE_OFF) {
            setVisibility(GONE);
            return;
        }
        handler.removeCallbacksAndMessages(null);
        unlocked = false;
        entered.setLength(0);
        updateDots();
        setAlpha(1f);
        setVisibility(VISIBLE);
        bringToFront();

        if (m == MODE_FACE_ANIM) {
            showingPasscode = false;
            dotsRow.setVisibility(GONE);
            keypadContainer.setVisibility(GONE);
            statusText.setText(R.string.lock_overlay_scanning);
            scanView.setState(FaceScanView.SCANNING);
            handler.postDelayed(this::playFaceAnimUnlock, 650);
        } else {
            showingPasscode = true;
            dotsRow.setVisibility(VISIBLE);
            keypadContainer.setVisibility(VISIBLE);
            statusText.setText(R.string.lock_overlay_enter_passcode);
            scanView.setState(FaceScanView.IDLE);
        }
    }

    boolean isLocked() {
        return getVisibility() == VISIBLE && !unlocked;
    }

    void onCredentialResult(boolean ok) {
        if (ok) unlockWithSuccess();
    }

    private void onKey(String key) {
        if (unlocked) return;
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        if ("⌫".equals(key)) {
            if (entered.length() > 0) entered.deleteCharAt(entered.length() - 1);
            updateDots();
            return;
        }
        if ("ID".equals(key)) {
            launchAndroidCredential();
            return;
        }
        if (entered.length() >= 4) return;
        entered.append(key);
        updateDots();
        if (entered.length() == 4) {
            String attempt = entered.toString();
            handler.postDelayed(() -> {
                if (verifyPin(activity, attempt)) {
                    unlockWithSuccess();
                } else {
                    performHapticFeedback(HapticFeedbackConstants.REJECT);
                    statusText.setText(R.string.lock_overlay_wrong_passcode);
                    scanView.setState(FaceScanView.FAIL);
                    ObjectAnimator shake = ObjectAnimator.ofFloat(
                            dotsRow, View.TRANSLATION_X, 0f, -24f, 24f, -18f, 18f, -8f, 8f, 0f);
                    shake.setDuration(360);
                    shake.start();
                    entered.setLength(0);
                    updateDots();
                    handler.postDelayed(() -> {
                        if (!unlocked) {
                            statusText.setText(R.string.lock_overlay_enter_passcode);
                            scanView.setState(FaceScanView.IDLE);
                        }
                    }, 900);
                }
            }, 90);
        }
    }

    private void playFaceAnimUnlock() {
        if (unlocked || getVisibility() != VISIBLE) return;
        unlockWithSuccess();
    }

    private void unlockWithSuccess() {
        if (unlocked) return;
        unlocked = true;
        statusText.setText(R.string.lock_overlay_unlocked);
        scanView.setState(FaceScanView.SUCCESS);
        performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        handler.postDelayed(() -> {
            animate().alpha(0f).setDuration(260).setInterpolator(new DecelerateInterpolator())
                    .setListener(new AnimatorListenerAdapter() {
                        @Override public void onAnimationEnd(Animator animation) {
                            setVisibility(GONE);
                            setAlpha(1f);
                            animate().setListener(null);
                        }
                    }).start();
        }, 320);
    }

    @SuppressWarnings("deprecation")
    private void launchAndroidCredential() {
        KeyguardManager km = activity.getSystemService(KeyguardManager.class);
        if (km == null || !km.isDeviceSecure()) {
            statusText.setText(R.string.lock_overlay_no_android_lock);
            return;
        }
        Intent i = km.createConfirmDeviceCredentialIntent(
                activity.getString(R.string.settings_lock_overlay),
                activity.getString(R.string.lock_overlay_subtitle));
        if (i != null) {
            try {
                activity.startActivityForResult(i, REQ_DEVICE_CREDENTIAL);
            } catch (RuntimeException ignored) {
                statusText.setText(R.string.lock_overlay_no_android_lock);
            }
        }
    }

    private void updateDots() {
        int filled = entered.length();
        for (int i = 0; i < dots.length; i++) {
            GradientDrawable gd = new GradientDrawable();
            gd.setShape(GradientDrawable.OVAL);
            if (i < filled) {
                gd.setColor(Color.WHITE);
            } else {
                gd.setColor(0x00FFFFFF);
                gd.setStroke(dp(1.5f), 0xB3FFFFFF);
            }
            dots[i].setBackground(gd);
        }
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private LinearLayout.LayoutParams lpWrap(int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    /** Crisp geometric Face-ID-style scanner ring (pure Canvas, zero camera access). */
    private static final class FaceScanView extends View {
        static final int IDLE = 0, SCANNING = 1, SUCCESS = 2, FAIL = 3;
        private int state = IDLE;
        private float phase;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private ValueAnimator anim;

        FaceScanView(Context c) {
            super(c);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setState(int s) {
            state = s;
            if (s == SCANNING) {
                if (anim == null) {
                    anim = ValueAnimator.ofFloat(0f, 360f);
                    anim.setDuration(1100);
                    anim.setRepeatCount(ValueAnimator.INFINITE);
                    anim.addUpdateListener(a -> {
                        phase = (float) a.getAnimatedValue();
                        invalidate();
                    });
                }
                if (!anim.isStarted()) anim.start();
            } else if (anim != null) {
                anim.cancel();
            }
            invalidate();
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (anim != null) anim.cancel();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) * 0.40f;
            float sw = Math.max(4f, r * 0.14f);
            paint.setStrokeWidth(sw);

            int color = state == SUCCESS ? 0xFF34D399
                    : state == FAIL ? 0xFFF87171
                    : state == SCANNING ? 0xFF38BDF8
                    : 0xCCFFFFFF;
            paint.setColor(color);

            // Corner scanner brackets
            float corner = r * 0.45f;
            float d = r * 1.05f;
            float l = cx - d, t = cy - d, ri = cx + d, b = cy + d;
            float br = r * 0.35f;
            oval.set(l, t, l + br * 2, t + br * 2);
            c.drawArc(oval, 180, 90, false, paint);
            c.drawLine(l + br, t, l + corner, t, paint);
            c.drawLine(l, t + br, l, t + corner, paint);

            oval.set(ri - br * 2, t, ri, t + br * 2);
            c.drawArc(oval, 270, 90, false, paint);
            c.drawLine(ri - corner, t, ri - br, t, paint);
            c.drawLine(ri, t + br, ri, t + corner, paint);

            oval.set(ri - br * 2, b - br * 2, ri, b);
            c.drawArc(oval, 0, 90, false, paint);
            c.drawLine(ri - corner, b, ri - br, b, paint);
            c.drawLine(ri, b - corner, ri, b - br, paint);

            oval.set(l, b - br * 2, l + br * 2, b);
            c.drawArc(oval, 90, 90, false, paint);
            c.drawLine(l + br, b, l + corner, b, paint);
            c.drawLine(l, b - corner, l, b - br, paint);

            if (state == SCANNING) {
                oval.set(cx - r * 0.62f, cy - r * 0.62f, cx + r * 0.62f, cy + r * 0.62f);
                c.drawArc(oval, phase, 140, false, paint);
                c.drawArc(oval, phase + 180, 80, false, paint);
            } else if (state == SUCCESS) {
                c.drawLine(cx - r * 0.38f, cy + r * 0.02f, cx - r * 0.08f, cy + r * 0.32f, paint);
                c.drawLine(cx - r * 0.08f, cy + r * 0.32f, cx + r * 0.40f, cy - r * 0.28f, paint);
            } else if (state == FAIL) {
                float e = r * 0.28f;
                c.drawLine(cx - e, cy - e, cx + e, cy + e, paint);
                c.drawLine(cx + e, cy - e, cx - e, cy + e, paint);
            } else {
                // Minimal lock icon / geometric glyph
                oval.set(cx - r * 0.24f, cy - r * 0.44f, cx + r * 0.24f, cy + r * 0.02f);
                c.drawArc(oval, 180, 180, false, paint);
                oval.set(cx - r * 0.36f, cy - r * 0.14f, cx + r * 0.36f, cy + r * 0.42f);
                c.drawRoundRect(oval, r * 0.10f, r * 0.10f, paint);
            }
        }
    }
}

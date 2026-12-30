# SPDX-License-Identifier: GPL-3.0-or-later

# /// script
# requires-python = ">=3.11"
# ///
"""Writes the PortalOS original geometric emblem (concentric emerald/cyan/violet
orbital portal rings around a crisp glowing core diamond on obsidian black):

  app/res/drawable/ic_launcher_foreground.xml   launcher icon foreground
  app/res/drawable/ic_launcher_monochrome.xml   themed monochrome launcher icon
  assets/idroid-logo.svg                        static emblem SVG
  assets/idroid-boot.svg                        animated boot emblem SVG (SMIL)

The geometry and timing match app/src/com/custom/myoslauncher/BootAnimation.java.

usage: python tools/gen_logo.py
"""
import os

BG = "#07090F"
VIOLET = "#7C3AED"
CYAN = "#06B6D4"
EMERALD = "#10B981"
ICE = "#ECFEFF"
WHITE = "#FFFFFF"


def circle_path(r):
    return f"M{-r:.2f},0A{r:.2f},{r:.2f} 0 1 0 {r:.2f},0A{r:.2f},{r:.2f} 0 1 0 {-r:.2f},0Z"


def ring_path(r_outer, r_inner):
    return circle_path(r_outer) + circle_path(r_inner)


def rounded_diamond(r):
    k = r * 0.42
    return (
        f"M0,{-r:.2f}"
        f"C{k:.2f},{-r:.2f} {r:.2f},{-k:.2f} {r:.2f},0"
        f"C{r:.2f},{k:.2f} {k:.2f},{r:.2f} 0,{r:.2f}"
        f"C{-k:.2f},{r:.2f} {-r:.2f},{k:.2f} {-r:.2f},0"
        f"C{-r:.2f},{-k:.2f} {-k:.2f},{-r:.2f} 0,{-r:.2f}Z"
    )


def launcher_foreground():
    outer = ring_path(28.0, 21.8)
    inner = ring_path(18.0, 13.0)
    core = rounded_diamond(8.8)
    return f"""<?xml version="1.0" encoding="utf-8"?>
<!-- Written by tools/gen_logo.py: original PortalOS geometric emblem. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <group
        android:translateX="54"
        android:translateY="54">
        <path android:fillColor="{VIOLET}" android:fillType="evenOdd" android:pathData="{outer}" />
        <path android:fillColor="{CYAN}" android:fillType="evenOdd" android:pathData="{inner}" />
        <path android:fillColor="{EMERALD}" android:pathData="{core}" />
        <path android:fillColor="{ICE}" android:pathData="{circle_path(3.2)}" />
    </group>
</vector>
"""


def launcher_monochrome():
    outer = ring_path(28.0, 21.2)
    core = rounded_diamond(11.5)
    return f"""<?xml version="1.0" encoding="utf-8"?>
<!-- Written by tools/gen_logo.py: original PortalOS monochrome emblem. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <group
        android:translateX="54"
        android:translateY="54">
        <path android:fillColor="{WHITE}" android:fillType="evenOdd" android:pathData="{outer}{core}" />
    </group>
</vector>
"""


def logo_svg():
    outer = ring_path(122.0, 94.0)
    inner = ring_path(78.0, 56.0)
    core = rounded_diamond(38.0)
    return f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="-200 -200 400 400" width="400" height="400" role="img" aria-label="PortalOS emblem">
<!-- Written by tools/gen_logo.py. -->
<title>PortalOS</title>
<rect x="-200" y="-200" width="400" height="400" rx="56" fill="{BG}"/>
<path fill="{VIOLET}" fill-rule="evenodd" d="{outer}"/>
<path fill="{CYAN}" fill-rule="evenodd" d="{inner}"/>
<path fill="{EMERALD}" d="{core}"/>
<path fill="{ICE}" d="{circle_path(14.0)}"/>
</svg>
"""


def boot_svg():
    outer = ring_path(122.0, 94.0)
    inner = ring_path(78.0, 56.0)
    core = rounded_diamond(38.0)
    return f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="-200 -200 400 400" width="400" height="400" role="img" aria-label="PortalOS boot animation">
<!-- Written by tools/gen_logo.py. -->
<title>PortalOS boot animation</title>
<rect x="-200" y="-200" width="400" height="400" rx="56" fill="{BG}"/>
<g>
  <animateTransform attributeName="transform" type="scale" values="0.96;1.04;0.96" dur="3.2s" repeatCount="indefinite"/>
  <path fill="{VIOLET}" fill-rule="evenodd" d="{outer}"/>
</g>
<g>
  <animateTransform attributeName="transform" type="rotate" from="0" to="360" dur="8s" repeatCount="indefinite"/>
  <path fill="{CYAN}" fill-rule="evenodd" d="{inner}"/>
</g>
<path fill="{EMERALD}" d="{core}"/>
<g>
  <animateTransform attributeName="transform" type="scale" values="0.85;1.15;0.85" dur="2.0s" repeatCount="indefinite"/>
  <path fill="{ICE}" d="{circle_path(14.0)}"/>
</g>
</svg>
"""


def main():
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    drawable_dir = os.path.join(root, "app", "res", "drawable")
    assets_dir = os.path.join(root, "assets")
    os.makedirs(drawable_dir, exist_ok=True)
    os.makedirs(assets_dir, exist_ok=True)
    with open(os.path.join(assets_dir, "idroid-logo.svg"), "w", encoding="utf-8", newline="\n") as f:
        f.write(logo_svg())
    with open(os.path.join(assets_dir, "idroid-boot.svg"), "w", encoding="utf-8", newline="\n") as f:
        f.write(boot_svg())
    with open(os.path.join(drawable_dir, "ic_launcher_foreground.xml"), "w", encoding="utf-8", newline="\n") as f:
        f.write(launcher_foreground())
    with open(os.path.join(drawable_dir, "ic_launcher_monochrome.xml"), "w", encoding="utf-8", newline="\n") as f:
        f.write(launcher_monochrome())
    print("Generated original PortalOS orbital portal icon and SVG assets.")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""渲染 UI 设计稿 PNG（仅设计预览工具，调用本机 Chrome/Edge 无头截图，不涉及桌面 App 代码）。"""
import os
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
HTML = os.path.join(HERE, "preview.html")

BROWSERS = [
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
]

TARGETS = [
    ("01_daily_light.png", "mode=daily&theme=light&device=gamepad&focusZone=grid&focusIdx=1", (1520, 952)),
    ("02_daily_dark.png", "mode=daily&theme=dark&device=gamepad&focusZone=grid&focusIdx=1", (1520, 952)),
    ("03_allapps_light.png", "mode=daily&theme=light&device=remote&drawer=1", (1520, 952)),
    ("04_extend_light.png", "mode=extend&theme=light&device=gamepad&focusZone=extdock&focusIdx=0", (1920, 1080)),
    ("05_extend_dark.png", "mode=extend&theme=dark&device=gamepad&focusZone=extdock&focusIdx=0", (1920, 1080)),
    ("06_extend_wallpaper_only.png", "mode=extend&theme=light&device=none&extDock=0", (1920, 1080)),
    ("07_overview_screens.png", "mode=overview&theme=light&device=gamepad&controlTarget=tablet", (1920, 1280)),
    ("08_remote_and_gamepad_keys.png", "mode=remap&theme=light&device=gamepad", (1920, 1340)),
    ("09_ext_handoff_gamepad.png", "mode=handoff&theme=light&device=gamepad", (1920, 1620)),
    ("10_ext_handoff_remote.png", "mode=handoff&theme=light&device=remote", (1920, 1620)),
    ("11_taskbar_light.png", "mode=taskbar&theme=light&device=remote&tbIdx=2&tbFocus=task", (1920, 1080)),
    ("12_taskbar_dark.png", "mode=taskbar&theme=dark&device=remote&tbIdx=2&tbFocus=task", (1920, 1080)),
    ("13_taskbar_action_light.png", "mode=taskbar&theme=light&device=remote&tbIdx=2&tbFocus=action&tbActionIdx=3", (1920, 1080)),
    ("14_taskbar_confirm_light.png", "mode=taskbar&theme=light&device=remote&tbIdx=2&confirm=1", (1920, 1080)),
]


def find_browser():
    for b in BROWSERS:
        if os.path.isfile(b):
            return b
    sys.exit("未找到 Chrome/Edge 浏览器")


def main():
    browser = find_browser()
    only = sys.argv[1] if len(sys.argv) > 1 else None
    prof = tempfile.mkdtemp(prefix="y700_ui_prof_")
    try:
        for name, params, (w, h) in TARGETS:
            if only and only not in name:
                continue
            out = os.path.join(HERE, name)
            if os.path.isfile(out):
                os.remove(out)
            url = f"file:///{HTML.replace(os.sep, '/')}?{params}&capture=1"
            args = [
                browser, "--headless=new", "--disable-gpu", "--no-sandbox",
                "--no-first-run", "--no-default-browser-check",
                "--hide-scrollbars", "--force-device-scale-factor=1",
                f"--user-data-dir={prof}",
                "--virtual-time-budget=2000",
                f"--window-size={w},{h}", "--default-background-color=ffffffff",
                f"--screenshot={out}", url,
            ]
            if os.name == "nt":
                arg_list = ",".join("'" + a.replace("'", "''") + "'" for a in args[1:])
                ps_cmd = (
                    f"$p = Start-Process -FilePath '{browser}' -ArgumentList @({arg_list}) "
                    f"-Wait -PassThru -NoNewWindow; exit $p.ExitCode"
                )
                subprocess.run(
                    ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", ps_cmd],
                    check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=60,
                )
            else:
                subprocess.run(args, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=60)
            size = os.path.getsize(out) if os.path.isfile(out) else 0
            print(f"{name}: {size/1024:.0f} KB ({w}x{h})")
    finally:
        shutil.rmtree(prof, ignore_errors=True)


if __name__ == "__main__":
    main()

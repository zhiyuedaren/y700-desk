# 外接屏闪屏「完全静止期」只读快照采集器（不修改任何系统设置，不改刷新率）
# 用法（在 y700-desk 仓库根目录执行）：
#   powershell -ExecutionPolicy Bypass -File tools/flicker/collect_still.ps1 -Duration 30
#   或指定设备：-Device 192.168.124.9:5555 -Adb D:\dev\tools\android-sdk\platform-tools\adb.exe
param(
    [string]$Adb = "D:\dev\tools\android-sdk\platform-tools\adb.exe",
    [string]$Device = "192.168.124.9:5555",
    [int]$Duration = 30,
    [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
if ([string]::IsNullOrEmpty($OutDir)) {
    $stamp = Get-Date -Format "yyyyMMdd_HHmmss"
    $OutDir = Join-Path (Get-Location) "tmp\flicker_$stamp"
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$shPath = Join-Path $scriptDir "still_monitor.sh"
$lfPath = Join-Path $OutDir "still_monitor_lf.sh"
$sh = [System.IO.File]::ReadAllText($shPath) -replace "`r`n", "`n"
[System.IO.File]::WriteAllText($lfPath, $sh, (New-Object System.Text.UTF8Encoding $false))

Write-Host "=== 采样前基础状态 ===" -ForegroundColor Cyan
$beforeInfo = & $Adb -s $Device shell 'echo -n "DP-1: "; cat /sys/class/drm/card0-DP-1/status 2>/dev/null; echo -n "min/peak: "; settings get system min_refresh_rate; settings get system peak_refresh_rate; dumpsys display | grep -E "mBaseDisplayInfo=|mOverrideDisplayInfo=" | cut -c1-230'
$beforeInfo | Tee-Object -FilePath (Join-Path $OutDir "before.txt")

$k0line = (& $Adb -s $Device shell 'su 0 -c "dmesg | tail -n 1"') | Select-Object -First 1
$k0 = [double](($k0line -replace '^\[([\d.]+)\].*','$1'))
Write-Host "kernel start monotonic ts = $k0"
Write-Host "开始采集 ${Duration} 秒，请保持不碰线、不锁屏、不按遥控器..." -ForegroundColor Yellow

& $Adb -s $Device push $lfPath /data/local/tmp/flicker_mon.sh | Out-Null
& $Adb -s $Device shell "su 0 -c 'sh /data/local/tmp/flicker_mon.sh $Duration > /data/local/tmp/flicker_mon_out.txt 2>&1'"
& $Adb -s $Device shell 'cat /data/local/tmp/flicker_mon_out.txt' > (Join-Path $OutDir "still_mon.txt")
& $Adb -s $Device shell 'rm -f /data/local/tmp/flicker_mon.sh /data/local/tmp/flicker_mon_out.txt; su 0 -c "dmesg"' > (Join-Path $OutDir "dmesg.txt")
& $Adb -s $Device shell 'logcat -d -v epoch -b all' > (Join-Path $OutDir "logcat.txt")

$pyFile = Join-Path $OutDir "parse.py"
$py = @'
import re, sys
from collections import Counter

root, k0 = sys.argv[1], float(sys.argv[2])
dm = open(root + "/dmesg.txt", encoding="utf-8", errors="ignore").read().splitlines()
k_lines = []
for l in dm:
    m = re.match(r"\[\s*([0-9.]+)\]", l)
    if m and float(m.group(1)) >= k0:
        k_lines.append((float(m.group(1)), l.strip()))
fps_ch = [x for x in k_lines if "Received fps change" in x[1]]
hpd = [x for x in k_lines if "hpd" in x[1].lower() or "link training" in x[1].lower()]

mon = open(root + "/still_mon.txt", encoding="utf-8", errors="ignore").read().splitlines()
hashes = [l.split() for l in mon if l.startswith("LAYER")]
lch = [(hashes[i][1], hashes[i][2]) for i in range(1, len(hashes)) if hashes[i][2] != hashes[i-1][2]]
modes = [l.split(None, 2)[2] for l in mon if l.startswith("MODE")]

lg = open(root + "/logcat.txt", encoding="utf-8", errors="ignore").read().splitlines()
t0 = int(hashes[0][1]) / 1000.0 if hashes else 0
t1 = int(hashes[-1][1]) / 1000.0 if hashes else 0
entries = []
for l in lg:
    m = re.search(r"(\d{10}\.\d{3,})\s+(\d+)\s+(\d+)\s+(\w)\s+([^:]+):\s*(.*)", l)
    if m and t0 - 1 <= float(m.group(1)) <= t1 + 1:
        entries.append((float(m.group(1)), m.group(5).strip(), m.group(6)))

print("\n================ 静态期摘要 ================")
print(f"1. 内核物理刷新率跳变 (Received fps change): {len(fps_ch)} 次")
for t, l in fps_ch[:20]:
    print("   ", l)
if len(fps_ch) > 1:
    ts = [x[0] for x in fps_ch]
    print("    跳变间隔(s):", [round(ts[i+1]-ts[i], 3) for i in range(min(len(ts)-1, 15))])
print(f"2. 外屏 DP 掉线/重训练事件: {len(hpd)} 次")
for t, l in hpd[:10]:
    print("   ", l)
print(f"3. 图层列表采样 {len(hashes)} 次，增删变化 {len(lch)} 次 -> {lch[:10]}")
print(f"4. 主屏 DisplayDeviceInfo mode/fps 取值集合: {set(modes)}")
for key in ["moveTaskToFront", "close - choose", "ContrastColorUtil", "VIDEOMODE", "isStylusTargetLayer"]:
    sub = [e for e in entries if key in e[2]]
    if sub:
        ts = [s[0] for s in sub]
        gaps = [round(ts[i+1]-ts[i], 3) for i in range(min(len(ts)-1, 10))]
        print(f"   [{key}] {len(sub)} 条, 间隔={gaps}, 样例={sub[0][1]}: {sub[0][2][:100]}")
print("原始文件保存在:", root)
'@
[System.IO.File]::WriteAllText($pyFile, $py, (New-Object System.Text.UTF8Encoding $false))
python $pyFile $OutDir $k0

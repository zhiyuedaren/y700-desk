#!/system/bin/sh
# 外接屏闪屏「完全静止期」采样器（只读，不修改任何系统设置）
# 用法（root 下）：sh still_monitor.sh [采样秒数=30]
# 输出到 stdout：
#   LAYER <epoch_ms> <图层列表md5前8位>
#   MODE  <epoch_ms> mode=<id> fps=<renderFrameRate>
DURATION=${1:-30}
end=$(( $(date +%s) + DURATION ))
last_s=0
while [ $(date +%s) -lt $end ]; do
  t=$(date +%s%3N)
  lh=$(dumpsys SurfaceFlinger --list | md5sum | cut -c1-8)
  echo "LAYER $t $lh"
  d=$(date +%s)
  if [ "$d" != "$last_s" ]; then
    last_s=$d
    m=$(dumpsys display | grep -m1 "DisplayDeviceInfo{" | sed 's/.*modeId \([0-9]*\).*renderFrameRate \([0-9.]*\).*/mode=\1 fps=\2/')
    echo "MODE $t $m"
  fi
  sleep 0.25
done

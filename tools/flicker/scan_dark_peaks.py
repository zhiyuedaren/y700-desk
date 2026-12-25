#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""外接屏内屏瞬态细横纹暗块扫描工具（在 PC 本地跑，绝不要 push 回平板 seek 4K）。

两种用法：
  # A. 直接扫描本地已下载的 MP4（推荐：先用 Iris 拉好片段再扫）
  python scan_dark_peaks.py --mp4 D:/path/clip.mp4 --out-dir tmp/flicker_hits

  # B. 直接从 Iris 灵眸拉历史缓存片段（自带独立 mTLS 客户端，默认 wait=False 秒切，避免等待未来分片卡住）
  #    证书默认在 ~/.iris（cert.pem / key.pem / ca.pem / config.json），手机 App 需开启「开放内网」
  python scan_dark_peaks.py --from-iris --host 192.168.124.12 --offset -40 --duration 30 --out-dir tmp/flicker_hits

依赖：pip install numpy opencv-python-headless

原理与判读要点（实战教训）：
  - 截屏 screencap / screenrecord 抓不到此类闪（采样间隔大 + 走软件合成快照），只有真实相机拍物理面板才抓得到。
  - 细横纹暗块特征：画面内容位置不变，局部区域（某块连续网格）在 1~5 帧内突然变暗，随后恢复。
  - 只输出「孤立瞬态尖峰」（排除持续变暗/切页面的内容变化），并打印相邻峰值间隔序列——
    该「间隔序列」可直接与内核 dmesg fps change 间隔或 logcat 周期事件间隔做【节奏指纹匹配】，
    不受两台设备墙上时钟偏差影响，比强行对齐绝对时间更可靠！
"""
import argparse
import http.client
import json
import os
import ssl
import sys
import time

import cv2
import numpy as np


def fetch_from_iris(args):
    host = args.host
    port = args.port
    if not host:
        cfg_path = os.path.expanduser(os.path.join(args.iris_dir, "config.json"))
        if os.path.exists(cfg_path):
            with open(cfg_path, "r", encoding="utf-8") as f:
                host = json.load(f).get("host")
            port = json.load(open(cfg_path, "r", encoding="utf-8")).get("port", port) if os.path.exists(cfg_path) else port
    if not host:
        raise SystemExit("未指定 --host，且 ~/.iris/config.json 不存在")

    d = os.path.expanduser(args.iris_dir)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_REQUIRED
    ctx.load_verify_locations(cafile=os.path.join(d, "ca.pem"))
    ctx.load_cert_chain(certfile=os.path.join(d, "cert.pem"), keyfile=os.path.join(d, "key.pem"))

    # 先查 /v1/info 看当前可用缓存区间，防止越界报错
    conn = http.client.HTTPSConnection(host, port, context=ctx, timeout=15)
    conn.request("GET", "/v1/info")
    resp = conn.getresponse()
    info_raw = resp.read()
    conn.close()
    if resp.status == 200:
        try:
            info = json.loads(info_raw.decode("utf-8"))
            print("[iris] buffer:", info.get("buffer"), "tier:", info.get("camera", {}).get("tierName"), flush=True)
        except Exception:
            pass

    os.makedirs(args.out_dir, exist_ok=True)
    mp4 = os.path.join(args.out_dir, f"iris_clip_{int(time.time())}.mp4")
    body = json.dumps({"offset": args.offset, "duration": args.duration, "wait": bool(args.wait)}).encode("utf-8")
    conn = http.client.HTTPSConnection(host, port, context=ctx, timeout=args.duration + 45)
    t0 = time.time()
    conn.request("POST", "/v1/clip", body=body, headers={"Content-Type": "application/json; charset=utf-8"})
    resp = conn.getresponse()
    raw = resp.read()
    conn.close()
    if resp.status != 200:
        raise SystemExit(f"Iris clip 失败 HTTP {resp.status}: {raw[:300]!r}")
    with open(mp4, "wb") as f:
        f.write(raw)
    print(f"[iris] saved {mp4} ({len(raw)} bytes, {time.time()-t0:.1f}s)", flush=True)
    return mp4


def scan_mp4(mp4, out_dir):
    os.makedirs(out_dir, exist_ok=True)
    cap = cv2.VideoCapture(mp4)
    fps = cap.get(cv2.CAP_PROP_FPS) or 30.0
    gray_small = []
    while True:
        ok, fr = cap.read()
        if not ok:
            break
        g = cv2.cvtColor(cv2.resize(fr, (240, 135)), cv2.COLOR_BGR2GRAY).astype(np.float32)
        gray_small.append(g)
        if len(gray_small) % 150 == 0:
            print(f"decoded {len(gray_small)} frames...", flush=True)
    cap.release()
    n = len(gray_small)
    if n < 10:
        raise SystemExit("视频帧数过少，无法分析")
    arr = np.array(gray_small)
    dur = (n - 1) / fps
    print(f"decoded done N={n} fps={fps:.2f} dur={dur:.3f}s", flush=True)

    peaks = []
    for i in range(4, n - 4):
        base = (arr[i - 4] + arr[i - 3] + arr[i + 3] + arr[i + 4]) / 4.0
        dark = base - arr[i]  # 正数=当前帧比前后基线暗
        blocks = dark.reshape(9, 15, 10, 24).mean(axis=(1, 3))
        peaks.append((float(blocks.max()), float(dark.mean()), i))
    peaks.sort(key=lambda x: -x[0])

    chosen = []
    for p in peaks:
        if p[0] < 6.0:  # 至少有一个 24x15 像素网格平均变暗 6 灰度以上
            break
        if all(abs(p[2] - q[2]) > 8 for q in chosen):  # 最小间隔 8 帧（约 0.26s）非极大抑制
            chosen.append(p)
    chosen.sort(key=lambda x: x[2])

    hits = [(round(i / fps, 3), round(mb, 2), round(md, 2), i) for mb, md, i in chosen]
    times = [h[0] for h in hits]
    intervals = [round(times[j + 1] - times[j], 3) for j in range(len(times) - 1)]

    print(f"\n暗块尖峰数量: {len(hits)}")
    print("峰值时刻(s):", times)
    print("相邻间隔序列(节奏指纹, s):", intervals)
    print("前 15 个峰值详情(t, 最大块变暗, 全屏均变暗, 帧号):", [h[:3] for h in hits[:15]])

    # 导出前 10 个最强峰的三帧对比（上=前3帧, 中=异常帧, 下=后3帧）
    by_strength = sorted(chosen, key=lambda x: -x[0])
    for mb, md, i in by_strength[:10]:
        trio = np.vstack([arr[i - 3], arr[i], arr[i + 3]])
        cv2.imwrite(os.path.join(out_dir, f"hit_{i/fps:.3f}s_blk{mb:.1f}.jpg"), np.clip(trio, 0, 255).astype(np.uint8))
    summary = os.path.join(out_dir, "peaks_summary.json")
    with open(summary, "w", encoding="utf-8") as f:
        json.dump({"source": mp4, "fps": fps, "duration": dur, "hits": hits, "intervals": intervals}, f, indent=2, ensure_ascii=False)
    print("三帧对比图与 peaks_summary.json 已保存到:", out_dir)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mp4", help="本地 MP4 路径")
    ap.add_argument("--from-iris", action="store_true", help="从 Iris 拉取片段")
    ap.add_argument("--host", default="", help="Iris 手机 IP（默认读 ~/.iris/config.json）")
    ap.add_argument("--port", type=int, default=8443)
    ap.add_argument("--iris-dir", default="~/.iris", help="mTLS 证书目录（默认 ~/.iris）")
    ap.add_argument("--offset", type=float, default=-40, help="回溯起点秒数（负数=过去，默认 -40）")
    ap.add_argument("--duration", type=float, default=30, help="片段时长秒（默认 30）")
    ap.add_argument("--wait", action="store_true", help="谨慎使用：等待未来分片落盘（实测偶发等待很久/超时，默认 False 秒切历史）")
    ap.add_argument("--out-dir", default="tmp/flicker_hits")
    args = ap.parse_args()

    mp4 = args.mp4
    if args.from_iris or not mp4:
        if not mp4 or args.from_iris:
            mp4 = fetch_from_iris(args)
    scan_mp4(mp4, args.out_dir)


if __name__ == "__main__":
    main()

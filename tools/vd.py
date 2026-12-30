#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""VDisp CLI client (stdlib only). 用法：

走 TCP 127.0.0.1（不是 abstract unix socket）：因为 daemon 以 uid 2000 运行在
u:r:shell:s0，而 App / proot 在 u:r:untrusted_app 域，SELinux 会拒绝跨域连 unix socket。

用法：
  python3 vd.py ping
  python3 vd.py create --w 1080 --h 2400 --dpi 480
  python3 vd.py state
  python3 vd.py start com.android.settings/.Settings
  python3 vd.py launch com.android.settings
  python3 vd.py tap 170 1600
  python3 vd.py swipe 100 100 500 500
  python3 vd.py text hello
  python3 vd.py key KEYCODE_BACK
  python3 vd.py shot /data/local/tmp/vdisp_shot.jpg
  python3 vd.py frame /data/local/tmp/vdisp_frame.jpg     # 抓一帧 JPEG
  python3 vd.py quit
  python3 vd.py selftest                        # 端到端验收（需要已在跑 daemon）
"""
import json
import socket
import struct
import sys
import time

CTRL_PORT = 18500
FRAMES_PORT = 18501
API_KEY = "c2c2394e01b2f8032ac2b4fb3506689936dadf0e4b476352d6ba15f69e525fec"


def req(obj, port=CTRL_PORT, timeout=20):
    if isinstance(obj, dict) and "key" not in obj:
        obj = dict(obj)
        obj["key"] = API_KEY
    s = socket.create_connection(("127.0.0.1", port), timeout=timeout)
    try:
        s.sendall((json.dumps(obj) + "\n").encode("utf-8"))
        buf = b""
        while not buf.endswith(b"\n"):
            d = s.recv(65536)
            if not d:
                break
            buf += d
        return json.loads(buf.decode("utf-8"))
    finally:
        s.close()


def grab_frame(port=FRAMES_PORT, timeout=8):
    """读一帧 [4字节大端长度][JPEG]。18501 需要先发一行 key；daemon 会给新连上的客户端补发最近一帧。"""
    s = socket.create_connection(("127.0.0.1", port), timeout=timeout)
    s.settimeout(timeout)
    try:
        s.sendall((API_KEY + "\n").encode("utf-8"))
        hdr = b""
        while len(hdr) < 4:
            d = s.recv(4 - len(hdr))
            if not d:
                raise IOError("eof on header")
            hdr += d
        n = struct.unpack(">I", hdr)[0]
        data = b""
        while len(data) < n:
            d = s.recv(min(65536, n - len(data)))
            if not d:
                raise IOError("eof on body")
            data += d
        return data
    finally:
        s.close()


def cmd_selftest():
    print("[1] ping      :", req({"cmd": "ping"}))
    r = req({"cmd": "create", "w": 1080, "h": 2400, "dpi": 480, "name": "vdisp"})
    print("[2] create    :", r)
    if not r.get("ok"):
        print("FAIL create")
        return 1
    vd = r["displayId"]
    print("[3] start app :", req({"cmd": "launch", "pkg": "com.android.settings"}))
    time.sleep(3)
    print("[4] state     :", req({"cmd": "state"}))
    f = grab_frame()
    print("[5] frame     : bytes=%d jpeg=%s" % (len(f), f[:3] == b"\xff\xd8\xff"))
    sh = req({"cmd": "screenshot", "path": "/data/local/tmp/vdisp_selftest.png"})
    print("[6] screenshot:", sh)
    h1 = grab_frame()
    print("[7] tap       :", req({"cmd": "tap", "x": 170, "y": 1600}))
    time.sleep(1.5)
    h2 = grab_frame()
    print("[8] changed   :", h1 != h2)
    print("[9] displayId :", vd)
    print("SELFTEST OK")
    return 0


def main(argv):
    if len(argv) < 2:
        print(__doc__)
        return 2
    c = argv[1]
    if c == "ping":
        print(req({"cmd": "ping"}))
    elif c == "state":
        print(req({"cmd": "state"}))
    elif c == "dests":
        print(req({"cmd": "dests"}))
    elif c == "methods":
        print(req({"cmd": "methods"}))
    elif c == "quit":
        print(req({"cmd": "quit"}))
    elif c == "destroy":
        print(req({"cmd": "destroy"}))
    elif c == "create":
        o = {"cmd": "create"}
        i = 2
        while i < len(argv):
            k = argv[i].lstrip("-")
            o[k] = argv[i + 1]
            i += 2
        for k in ("w", "h", "dpi"):
            if k in o:
                o[k] = int(o[k])
        print(req(o))
    elif c == "start":
        print(req({"cmd": "start", "component": argv[2]}))
    elif c == "launch":
        print(req({"cmd": "launch", "pkg": argv[2]}))
    elif c == "tap":
        print(req({"cmd": "tap", "x": int(argv[2]), "y": int(argv[3])}))
    elif c == "swipe":
        print(req({"cmd": "swipe", "x1": int(argv[2]), "y1": int(argv[3]),
                   "x2": int(argv[4]), "y2": int(argv[5]),
                   "dur": int(argv[6]) if len(argv) > 6 else 300}))
    elif c == "text":
        print(req({"cmd": "text", "text": argv[2]}))
    elif c == "key":
        print(req({"cmd": "key", "code": argv[2]}))
    elif c == "quality":
        o = {"cmd": "quality"}
        if len(argv) > 2:
            o["q"] = int(argv[2])
        if len(argv) > 3:
            o["interval"] = int(argv[3])
        print(req(o))
    elif c == "shot":
        print(req({"cmd": "screenshot", "path": argv[2] if len(argv) > 2 else "/data/local/tmp/vdisp_shot.png"}))
    elif c == "frame":
        out = argv[2] if len(argv) > 2 else "/data/local/tmp/vdisp_frame.jpg"
        d = grab_frame()
        with open(out, "wb") as f:
            f.write(d)
        print("saved %d bytes -> %s" % (len(d), out))
    elif c == "selftest":
        return cmd_selftest()
    else:
        print("unknown command: " + c)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

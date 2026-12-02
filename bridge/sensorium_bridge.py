"""
Sensorium stdio bridge for Claude Code (or any MCP client).

Claude Code launches this script; it
  1. runs `adb forward tcp:8765 tcp:8765` so the phone's loopback server is reachable over USB,
  2. reads the bearer token straight from the (debuggable) app on the phone — nothing secret lives in config,
  3. relays newline-delimited JSON-RPC from stdin to http://127.0.0.1:8765/mcp and writes replies to stdout.

If the phone is unplugged, the server still initialises (so the client shows no error) and tool calls
explain how to reconnect.
"""
import json
import os
import re
import subprocess
import sys
import threading
import urllib.error
import urllib.request

PORT = 8765
URL = f"http://127.0.0.1:{PORT}/mcp"
ADB = os.environ.get("SENSORIUM_ADB") or os.path.expanduser(r"~\Desktop\scrcpy-win64-v4.1\adb.exe")
if not os.path.exists(ADB):
    ADB = "adb"
PKG = "app.sensorium"

out_lock = threading.Lock()
state = {"token": None}


def log(*a):
    print("[sensorium-bridge]", *a, file=sys.stderr, flush=True)


def adb(*args, timeout=10):
    try:
        # stdin=DEVNULL matters: `adb shell` would otherwise swallow the MCP messages arriving on our stdin
        r = subprocess.run([ADB, *args], stdin=subprocess.DEVNULL, capture_output=True, timeout=timeout,
                           creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        return r.returncode, r.stdout.decode("utf-8", "replace")
    except Exception as e:  # adb missing, timeout…
        return 1, str(e)


def connect():
    """Forward the port and fetch the token. Returns True when the phone answered."""
    adb("forward", f"tcp:{PORT}", f"tcp:{PORT}")
    code, xml = adb("shell", "run-as", PKG, "cat", "shared_prefs/sensorium.xml")
    m = re.search(r'name="token">([0-9a-f]+)<', xml or "")
    if m:
        state["token"] = m.group(1)
        return True
    log("could not read token:", (xml or "").strip()[:200])
    return False


def post(msg):
    body = json.dumps(msg).encode("utf-8")
    req = urllib.request.Request(URL, data=body, headers={
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream",
        "Authorization": f"Bearer {state['token'] or ''}",
    })
    with urllib.request.urlopen(req, timeout=3600) as r:
        data = r.read().decode("utf-8")
        return json.loads(data) if data.strip() else None


def emit(obj):
    line = json.dumps(obj, ensure_ascii=False) + "\n"
    with out_lock:
        sys.stdout.buffer.write(line.encode("utf-8"))
        sys.stdout.buffer.flush()


OFFLINE = ("The Sensorium phone is not reachable. Ask the human to plug the phone in over USB (USB debugging on), "
           "open the Sensorium app, and make sure it is not paused. Then try again.")


def local_fallback(msg):
    mid, method = msg.get("id"), msg.get("method")
    if method == "initialize":
        pv = (msg.get("params") or {}).get("protocolVersion", "2025-06-18")
        return {"jsonrpc": "2.0", "id": mid, "result": {
            "protocolVersion": pv,
            "capabilities": {"tools": {"listChanged": False}},
            "serverInfo": {"name": "sensorium", "title": "Sensorium (phone offline)", "version": "bridge"},
            "instructions": OFFLINE}}
    if method == "tools/list":
        return {"jsonrpc": "2.0", "id": mid, "result": {"tools": []}}
    if method == "ping":
        return {"jsonrpc": "2.0", "id": mid, "result": {}}
    if method == "tools/call":
        return {"jsonrpc": "2.0", "id": mid, "result": {
            "content": [{"type": "text", "text": OFFLINE}], "isError": True}}
    return {"jsonrpc": "2.0", "id": mid, "error": {"code": -32000, "message": OFFLINE}}


def handle(msg):
    for attempt in range(2):
        try:
            if state["token"] is None and not connect():
                raise ConnectionError("no token")
            reply = post(msg)
            if reply is not None and "id" in msg:
                emit(reply)
            return
        except urllib.error.HTTPError as e:
            if e.code == 401 and attempt == 0:
                state["token"] = None  # token was rotated in the app
                continue
            log("HTTP", e.code)
            break
        except Exception as e:
            log("relay failed:", e)
            if attempt == 0:
                state["token"] = None
                connect()
                continue
            break
    if "id" in msg:
        emit(local_fallback(msg))


def main():
    connect()
    workers = []
    while True:
        raw = sys.stdin.buffer.readline()
        if not raw:
            break
        line = raw.decode("utf-8", "replace").strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except json.JSONDecodeError:
            continue
        # tool calls can block for minutes (waiting for the human), so each request gets its own thread
        t = threading.Thread(target=handle, args=(msg,))
        t.start()
        workers = [w for w in workers if w.is_alive()] + [t]
    for w in workers:  # stdin closed: let in-flight replies finish
        w.join(timeout=30)


if __name__ == "__main__":
    main()

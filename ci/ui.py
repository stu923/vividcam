"""Tiny helper for the emulator test: read the screen, wait for text, tap things."""
import re, subprocess, sys, time
def dump():
    subprocess.run(["adb", "shell", "uiautomator", "dump", "/sdcard/u.xml"], capture_output=True)
    x = subprocess.run(["adb", "shell", "cat", "/sdcard/u.xml"], capture_output=True, text=True).stdout
    out = []
    for m in re.finditer(r'<node[^>]*?text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x):
        t = m.group(1).replace("&#10;", " ")
        if t: out.append((t, (int(m.group(2)) + int(m.group(4))) // 2, (int(m.group(3)) + int(m.group(5))) // 2))
    return out
def wait(patterns, secs):
    end = time.time() + secs
    while time.time() < end:
        nodes = dump()
        for t, x, y in nodes:
            for p in patterns:
                if re.search(p, t): return p, t
        time.sleep(4)
    return None, ""
cmd = sys.argv[1]
if cmd == "wait":
    p, t = wait(sys.argv[3:], int(sys.argv[2])); print("MATCH:", p, "|", t); sys.exit(0 if p else 1)
if cmd == "texts":
    for t, x, y in dump(): print(repr(t))
if cmd == "tap_lowest":      # tap the smallest "NNNp" quality button
    best = None
    for t, x, y in dump():
        m = re.match(r"(\d+)p", t)
        if m and (best is None or int(m.group(1)) < best[0]): best = (int(m.group(1)), x, y, t)
    if not best:
        for t, x, y in dump():
            if t.strip() in ("Best available", "Smaller file") or re.match(r"(Best available|Smaller file) \d", t): best = (0, x, y, t)
    if not best: print("no quality buttons"); sys.exit(1)
    print("tapping", best[3]); subprocess.run(["adb", "shell", "input", "tap", str(best[1]), str(best[2])])

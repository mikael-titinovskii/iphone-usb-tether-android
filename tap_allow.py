import os, re, subprocess, sys

xml = open(sys.argv[1], encoding="utf-8", errors="replace").read()
print("xml bytes:", len(xml))
for m in re.finditer(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
    text = m.group(1).strip()
    if text and any(k in text.lower() for k in ("allow", "ok", "разреш")):
        x1, y1, x2, y2 = map(int, m.groups()[1:])
        x, y = (x1 + x2) // 2, (y1 + y2) // 2
        print("tap", repr(text), "at", x, y)
        subprocess.run([os.environ["ADB"], "-s", os.environ["SER"],
                        "shell", "input", "tap", str(x), str(y)])
        break
else:
    print("no allow/ok button found")

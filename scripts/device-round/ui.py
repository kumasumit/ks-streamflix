#!/usr/bin/env python3
"""Reads a uiautomator dump for the device round (run as: python3 -I ui.py DUMP.xml COMMAND [ARGS]).
Commands (exit 0 = yes, 1 = no, 2 = unreadable dump):
  texts                      every text / content description, one per line
  has LABEL[|LABEL2]         a node's text or description equals one of the labels (case-insensitive)
  hasc WORD[|WORD2]          some text or description contains one of the words
  xy LABEL[|LABEL2]          centre "x y" of the first node with that label (exact first, then contains)
  rowxy HEADER TEXT          centre of the node TEXT on the same row as the node HEADER (a section's "See all")
  screen                     "W H" of the screen (the root node's bounds)
  page                       "N M" for "Page N of M" (English) or "M में से पेज N" (Hindi)
  focus                      "label<TAB>l,t,r,b" of the focused node (label: its text/description or its first descendant's)
  inside LABEL...            "LABEL<TAB>OK|OUT|MISSING<TAB>l,t,r,b" per label: OK = fully inside the screen
  str FILE KEY               the string KEY of a language JSON file (no dump needed)
  tr EN.json[,MORE] HI.json[,MORE] TEXT  the Hindi text for an English interface text (no dump needed)
"""
import json, re, sys
import xml.etree.ElementTree as ET

B = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")

def load(path):
    s = open(path, encoding="utf-8", errors="replace").read()
    i, j = s.find("<?xml"), s.rfind("</hierarchy>")
    if i < 0 or j < 0:
        sys.exit(2)
    try:
        return ET.fromstring(s[i:j + len("</hierarchy>")].split("?>", 1)[1])
    except ET.ParseError:
        sys.exit(2)

def box(n):
    m = B.match(n.get("bounds", ""))
    return tuple(map(int, m.groups())) if m else None

def labels(n):
    # a leading arrow is decoration ("← Back"); zero-width spaces are dropped
    return [t.replace("\u200b", "").lstrip("← ").strip() for t in (n.get("text"), n.get("content-desc")) if t and t.strip()]

def label_of(n):
    own = labels(n)
    if own:
        return own[0]
    for d in n.iter("node"):
        if d is not n and labels(d):
            return labels(d)[0]
    return ""

def find(root, wanted):
    ws = [w.lower() for w in wanted.split("|")]
    exact = [n for n in root.iter("node") if any(l.lower() in ws for l in labels(n))]
    if exact:
        return exact[0]
    for n in root.iter("node"):
        if any(w in l.lower() for w in ws for l in labels(n)):
            return n
    return None

def main():
    if sys.argv[1] == "str":
        d = json.load(open(sys.argv[2], encoding="utf-8")); print(d.get(sys.argv[3], "")); return 0
    if sys.argv[1] == "tr":
        def merged(paths):
            d = {}
            for p in paths.split(","):
                try: d.update(json.load(open(p, encoding="utf-8")))
                except OSError: pass
            return d
        en = merged(sys.argv[2]); hi = merged(sys.argv[3])
        key = next((k for k, v in en.items() if v == sys.argv[4]), None); print(hi.get(key, "") if key else ""); return 0
    root = load(sys.argv[1]); cmd = sys.argv[2]; args = sys.argv[3:]
    nodes = list(root.iter("node"))
    if cmd == "texts":
        for n in nodes:
            for l in labels(n): print(l)
    elif cmd == "has":
        ws = [w.lower() for w in args[0].split("|")]
        return 0 if any(l.lower() in ws for n in nodes for l in labels(n)) else 1
    elif cmd == "hasc":
        ws = [w.lower() for w in args[0].split("|")]
        return 0 if any(w in l.lower() for n in nodes for l in labels(n) for w in ws) else 1
    elif cmd == "xy":
        n = find(root, args[0]); b = box(n) if n is not None else None
        if not b: return 1
        print((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)
    elif cmd == "rowxy":
        h = find(root, args[0]); hb = box(h) if h is not None else None
        if not hb: return 1
        for n in nodes:
            b = box(n)
            if b and n is not h and any(l.lower() == args[1].lower() for l in labels(n)) and b[1] < hb[3] and b[3] > hb[1]:
                print((b[0] + b[2]) // 2, (b[1] + b[3]) // 2); return 0
        return 1
    elif cmd == "screen":
        b = box(nodes[0]); print(b[2] - b[0], b[3] - b[1])
    elif cmd == "page":
        for n in nodes:
            for l in labels(n):
                m = re.fullmatch(r"Page (\d+) of (\d+)", l)
                if m: print(m.group(1), m.group(2)); return 0
                m = re.fullmatch(r"(\d+) में से पेज (\d+)", l)
                if m: print(m.group(2), m.group(1)); return 0
        return 1
    elif cmd == "focus":
        cand = [n for n in nodes if n.get("focused") == "true" and n is not nodes[0] and box(n) and label_of(n)]
        if not cand: return 1
        n = cand[-1]; print(label_of(n) + "\t" + ",".join(map(str, box(n)))); return 0
    elif cmd == "inside":
        sb = box(nodes[0]); W, H = sb[2], sb[3]; bad = 0
        for w in args:
            n = find(root, w); b = box(n) if n is not None else None
            if not b: print(f"{w}\tMISSING\t"); bad += 1; continue
            ok = b[0] >= 0 and b[1] >= 0 and b[2] <= W and b[3] <= H
            bad += 0 if ok else 1
            print(f"{w}\t{'OK' if ok else 'OUT'}\t{','.join(map(str, b))}")
        return 1 if bad else 0
    return 0

sys.exit(main())

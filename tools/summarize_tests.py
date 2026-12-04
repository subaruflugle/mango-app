#!/usr/bin/env python3
"""Reads the JUnit results of one run and prints one line per source: RESULT<TAB>name<TAB>test=ok|message ..."""
import glob, sys, xml.etree.ElementTree as ET
res = {}
for f in glob.glob(sys.argv[1] + "/*.xml"):
    for tc in ET.parse(f).getroot().iter("testcase"):
        parts = tc.get("name", "").split("|")
        if len(parts) < 3:
            continue
        test, src = parts[1], parts[2].strip()
        bad = tc.find("failure") if tc.find("failure") is not None else tc.find("error")
        skipped = tc.find("skipped") is not None
        msg = "skip" if skipped else ("ok" if bad is None else ((bad.get("message") or bad.get("type") or "fail").replace("\n", " ").replace("\t", " ")[:140]))
        res.setdefault(src, {})[test] = msg
for s in sorted(res):
    print("RESULT\t" + s + "\t" + "\t".join(f"{t}={m}" for t, m in sorted(res[s].items())))

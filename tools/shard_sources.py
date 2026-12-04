#!/usr/bin/env python3
"""Prints the comma separated names of the normal sources of shard I of N (hidden ones and @Broken ones left out)."""
import os, re, sys
root, i, n = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
removed = set(re.findall(r'"([A-Z0-9_]+)"', open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app/src/main/kotlin/org/koitharu/kotatsu/core/parser/bundle/RemovedSources.kt")).read()))
ANN = re.compile(r'@MangaSourceParser\(\s*"([^"]+)"\s*,\s*"([^"]*)"\s*(?:,\s*"([^"]*)")?([^)]*)\)')
names = []
for dp, _, fs in os.walk(os.path.join(root, "src", "main")):
    for f in fs:
        if not f.endswith(".kt"):
            continue
        t = open(os.path.join(dp, f), encoding="utf-8", errors="ignore").read()
        ms = list(ANN.finditer(t))
        for k, m in enumerate(ms):
            pre = t[(ms[k - 1].end() if k else 0):m.start()]
            if "HENTAI" in m.group(4) or "@Broken" in pre[-200:] or m.group(1) in removed:
                continue
            names.append(m.group(1))
names = sorted(set(names))
print(",".join(names[i::n]))

#!/usr/bin/env python3
"""Lists every normal (non-adult) source of the parsers repository and checks whether its site is still there."""
import concurrent.futures as cf, json, os, re, socket, sys, time
import requests, urllib3
urllib3.disable_warnings()

ROOT = sys.argv[1]
ANN = re.compile(r'@MangaSourceParser\(\s*"([^"]+)"\s*,\s*"([^"]*)"\s*(?:,\s*"([^"]*)")?([^)]*)\)')
DOM = re.compile(r'"((?:[a-z0-9-]+\.)+[a-z]{2,})(?:/[^"]*)?"', re.I)
BAD_EXT = {"kt", "png", "jpg", "jpeg", "gif", "webp", "json", "html", "php", "js", "css", "txt", "xml", "svg", "ico", "mp4", "com.au.x"}

def domains_in(text):
    out = []
    m = re.search(r'ConfigKey\.Domain\(([^)]*)\)', text)
    if m:
        out += re.findall(r'"([^"]+)"', m.group(1))
    if not out:
        for d in DOM.findall(text):
            if d.rsplit(".", 1)[-1].lower() in BAD_EXT or d.lower().startswith(("org.koitharu", "android.", "java.")):
                continue
            out.append(d)
            break
    return [d.strip().lower() for d in out]

sources = []
for dp, _, fs in os.walk(os.path.join(ROOT, "src")):
    for f in fs:
        if not f.endswith(".kt"):
            continue
        t = open(os.path.join(dp, f), encoding="utf-8", errors="ignore").read()
        ms = list(ANN.finditer(t))
        if not ms:
            continue
        fallback = domains_in(t)
        for i, m in enumerate(ms):
            end = ms[i + 1].start() if i + 1 < len(ms) else len(t)
            ds = domains_in(t[m.end():end]) or fallback
            adult = "HENTAI" in m.group(4)
            seg = t[m.end():end]
            lu = re.search(r'override val listUrl\s*=\s*"([^"]*)"', seg) or (re.search(r'override val listUrl\s*=\s*"([^"]*)"', t) if len(ms) == 1 else None)
            fam = re.search(r'/site/([^/]+)/', "/" + os.path.relpath(os.path.join(dp, f), ROOT).replace(os.sep, "/").split("kotlin/org/koitharu/kotatsu/parsers/", 1)[-1])
            sources.append({"listUrl": lu.group(1) if lu else None, "family": fam.group(1) if fam else None, "name": m.group(1), "title": m.group(2), "lang": m.group(3) or "", "adult": adult, "domain": ds[0] if ds else None, "file": os.path.relpath(os.path.join(dp, f), ROOT)})

normal = [s for s in sources if not s["adult"]]
print(f"sources: {len(sources)}, adult skipped: {len(sources)-len(normal)}, normal: {len(normal)}, without domain: {sum(1 for s in normal if not s['domain'])}")

UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
PARK = re.compile(r"domain (is )?for sale|buy this domain|this domain (may be|is) for sale|parked free|domain parking|sedoparking|hugedomains|afternic|dan\.com/|expired domain|domain has expired|account suspended|this site can.t be reached", re.I)

def probe(domain):
    last = None
    for scheme in ("https", "http"):
        try:
            r = requests.get(f"{scheme}://{domain}/", headers={"User-Agent": UA, "Accept-Language": "en,ar;q=0.8"}, timeout=25, allow_redirects=True, verify=False)
            body = r.text[:6000] if "text" in r.headers.get("content-type", "text") else ""
            srv = (r.headers.get("server", "") + " " + ("cf-ray" if "cf-ray" in r.headers else "")).lower()
            return {"status": r.status_code, "final": r.url, "server": srv.strip(), "parked": bool(PARK.search(body)) and r.status_code < 400, "challenge": bool(re.search(r"just a moment|ddos-guard|attention required|cf-browser-verification|checking your browser", body, re.I)), "len": len(r.content)}
        except requests.exceptions.RequestException as e:
            c = e
            while c.__context__ and not isinstance(c, socket.gaierror):
                c = c.__context__
            last = {"error": "dns" if isinstance(c, socket.gaierror) or "Name or service not known" in str(e) or "NameResolutionError" in str(e) else type(e).__name__}
    return last

def classify(r):
    if r is None:
        return "unreachable"
    if "error" in r:
        return "dead_dns" if r["error"] == "dns" else "unreachable"
    s = r["status"]
    if r["parked"]:
        return "parked"
    if s in (404, 410):
        return "gone_http"
    if s in (403, 429, 503, 520, 521, 522, 523, 524, 525, 526) and (r["challenge"] or "cloudflare" in r["server"] or "cf-ray" in r["server"] or "ddos" in r["server"] or s in (403, 429)):
        return "alive_protected"
    if s >= 500:
        return "error5xx"
    return "alive"

doms = sorted({s["domain"] for s in normal if s["domain"]})
res = {}
def run(ds):
    with cf.ThreadPoolExecutor(40) as ex:
        for d, r in zip(ds, ex.map(probe, ds)):
            res[d] = r
run(doms)
bad = [d for d in doms if classify(res[d]) in ("dead_dns", "unreachable", "gone_http", "error5xx", "parked")]
print(f"first pass: {len(doms)} domains, {len(bad)} suspicious; waiting then re-checking")
time.sleep(120)
run(bad)

FAMS = ("mangareader", "keyoapp", "zmanga", "madtheme", "foolslide", "fmreader", "animebootstrap", "scan", "mangabox", "wpcomics")
fam_default = {}
for fam in FAMS:
    for dp, _, fs in os.walk(os.path.join(ROOT, "src")):
        if dp.endswith("/site/" + fam):
            for f in fs:
                mm = re.search(r'open val listUrl\s*=\s*"([^"]*)"', open(os.path.join(dp, f), encoding="utf-8", errors="ignore").read())
                if mm:
                    fam_default[fam] = mm.group(1)
print("family defaults:", fam_default)
from urllib.parse import urljoin
def probe_list(s):
    d = res.get(s["domain"])
    if not d or "error" in d or d["status"] != 200 or d["parked"] or d["challenge"]:
        return None
    lu = s["listUrl"] if s["listUrl"] is not None else fam_default.get(s["family"])
    if not lu:
        return None
    try:
        r = requests.get(urljoin(d["final"], lu), headers={"User-Agent": UA}, timeout=25, allow_redirects=True, verify=False)
        return {"status": r.status_code, "url": r.url}
    except requests.exceptions.RequestException:
        return None
cand = [s for s in normal if s["domain"] and s["family"] in FAMS and classify(res[s["domain"]]) == "alive"]
with cf.ThreadPoolExecutor(40) as ex:
    for s, r in zip(cand, ex.map(probe_list, cand)):
        s["list_probe"] = r

def reg(h):
    h = re.sub(r"^www\.", "", h.lower())
    p = h.split(".")
    return ".".join(p[-3:]) if len(p) > 2 and p[-2] in ("co", "com", "org", "net") else ".".join(p[-2:])

report = {}
for s in normal:
    d = s["domain"]
    k = "no_domain" if not d else classify(res[d])
    if k.startswith("alive") and res[d]:
        fh = re.sub(r"^https?://", "", res[d]["final"]).split("/")[0]
        if reg(fh) != reg(d):
            k = "alive_moved"
            s["moved_to"] = fh
    if k == "alive" and s.get("list_probe") and s["list_probe"]["status"] in (404, 410):
        k = "listing_gone"
    s["verdict"] = k
    s["detail"] = res.get(d)
    report.setdefault(k, []).append(s)

for k in ("listing_gone", "dead_dns", "unreachable", "gone_http", "parked", "error5xx", "alive_moved", "no_domain"):
    print(f"\n=== {k}: {len(report.get(k, []))} ===")
    for s in sorted(report.get(k, []), key=lambda x: (x["lang"], x["name"])):
        extra = (s.get("list_probe") or {}).get("url") if k == "listing_gone" else s.get("moved_to") or (s["detail"] or {}).get("error") or (s["detail"] or {}).get("status", "")
        print(f"{s['name']}\t{s['lang']}\t{s['domain']}\t{extra}")
print("\nTOTALS:", {k: len(v) for k, v in report.items()})
os.makedirs("out", exist_ok=True)
json.dump(report, open("out/report.json", "w"), ensure_ascii=False, indent=1)

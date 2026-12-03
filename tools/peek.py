import re, requests, urllib3, sys
urllib3.disable_warnings()
for d in sys.argv[1:]:
    try:
        r = requests.get("https://" + d + "/", headers={"User-Agent": "Mozilla/5.0 (Linux; Android 14) Chrome/124.0 Mobile Safari/537.36"}, timeout=25, verify=False)
        t = re.search(r"<title[^>]*>(.*?)</title>", r.text, re.I | re.S)
        m = re.search(r"domain (is )?for sale|buy this domain|this domain (may be|is) for sale|parked free|domain parking|sedoparking|hugedomains|afternic|dan\.com/|expired domain|domain has expired|account suspended", r.text, re.I)
        print(d, r.status_code, r.url, len(r.text), "| title:", (t.group(1).strip()[:70] if t else None), "| marker:", m.group(0) if m else None)
    except Exception as e:
        print(d, "ERR", type(e).__name__)

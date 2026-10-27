import sys, json, re
sys.path.insert(0, __file__.rsplit("/docs/",1)[0] + "/server")
from datetime import datetime
from evals.messages.v2 import cases
from evals.messages.benchmark import ANY
import dateparser
from dateparser.search import search_dates
n=okd=okt=0; nd=nt=0; rows=[]
for c in cases():
    wd, wt = c.expect.get("date"), c.expect.get("time")
    if wd in (ANY,None) and wt in (ANY,None): continue
    now = datetime.fromisoformat(c.now).replace(tzinfo=None)
    s = {"RELATIVE_BASE": now, "PREFER_DATES_FROM": "future", "RETURN_TIME_AS_PERIOD": True}
    try: found = search_dates(c.text, languages=["en","sw"], settings=s) or []
    except Exception as e: found=[]
    gd = gt = None
    for frag, dt in found:
        if re.search(r"\d|kesho|leo|today|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday|jumatatu|jumanne|jumatano|alhamisi|ijumaa|jumamosi|jumapili|saa", frag, re.I):
            gd = gd or dt.date().isoformat()
            if dt.hour or dt.minute or re.search(r"\d\s*(am|pm|:)|saa", frag, re.I): gt = gt or dt.strftime("%H:%M")
    if wd not in (ANY,None):
        nd+=1; okd += gd==wd
    if wt not in (ANY,None):
        nt+=1; okt += gt==wt
    if (wd not in (ANY,None) and gd!=wd) or (wt not in (ANY,None) and gt!=wt):
        rows.append(f"{c.id} {c.text[:55]!r} want {wd} {wt} got {gd} {gt} {[f for f,_ in found]}")
print(f"dateparser en+sw: dates {okd}/{nd}, times {okt}/{nt}")
print("\n".join(rows[:60]))

import sys, re, json, numpy as np
sys.path.insert(0, __file__.rsplit("/docs/",1)[0] + "/server")
from evals.messages.v2 import cases, near, table, Tally, tally
from evals.messages.benchmark import Reading
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from scipy.sparse import hstack, csr_matrix
ALL = cases()
held = [c for c in ALL if c.split=="heldout"]; dev=[c for c in ALL if c.split!="heldout"]
syn=[]
for l in open(__file__.rsplit("/",1)[0] + "/synthetic-train.txt"):
    if l.startswith("#") or not l.strip(): continue
    k,g,t = l.rstrip("\n").split("|",2)
    syn.append((t, g=="1", k))
leak=[s for s in syn if any(near(s[0],h.text) for h in held)]
syn=[s for s in syn if s not in leak]
print("synthetic", len(syn), "dropped as near held-out:", len(leak), [l[0] for l in leak])
TIME=re.compile(r"\b\d{1,2}[:.]\d{2}\b|\b\d{1,2}\s?(am|pm)\b|\bsaa\s+\w+",re.I); UNIT=re.compile(r"\b(cosc\s?)?\d{3}\b",re.I)
def cues(t,g):
    return [g, bool(TIME.search(t)), bool(UNIT.search(t)), "?" in t, bool(re.search(r"\bbrian|mbuya\b",t,re.I))]
use_mode = "--use" in sys.argv
if use_mode:
    from mediapipe.tasks import python as mp
    from mediapipe.tasks.python import text as mpt
    emb = mpt.TextEmbedder.create_from_options(mpt.TextEmbedderOptions(base_options=mp.BaseOptions(model_asset_path="use.tflite"), l2_normalize=True))
    def E(ts): return np.array([emb.embed(t).embeddings[0].embedding for t in ts])
train = [(c.text, c.group, c.kinds[0]) for c in dev] + (syn if "--nosyn" not in sys.argv else [])
X_t=[t for t,_,_ in train]; y=[k for _,_,k in train]
cv=TfidfVectorizer(analyzer="char_wb", ngram_range=(2,5), sublinear_tf=True, lowercase=True)
wv=TfidfVectorizer(analyzer="word", ngram_range=(1,2), sublinear_tf=True, token_pattern=r"[^\W_]+")
def feats(ts,gs,fit=False):
    a = cv.fit_transform(ts) if fit else cv.transform(ts)
    b = wv.fit_transform(ts) if fit else wv.transform(ts)
    parts=[a,b,csr_matrix(np.array([cues(t,g) for t,g in zip(ts,gs)],float))]
    if use_mode: parts.append(csr_matrix(E(ts)*2))
    return hstack(parts).tocsr()
Xtr=feats(X_t,[g for _,g,_ in train],fit=True)
clf=LogisticRegression(C=8, max_iter=3000, class_weight="balanced").fit(Xtr,y)
P=clf.predict_proba(feats([c.text for c in held],[c.group for c in held]))
readings={}
for c,p in zip(held,P):
    i=p.argmax(); readings[c.id]=Reading(kind=clf.classes_[i], confidence=float(p[i]))
th = float(next((a.split("=")[1] for a in sys.argv if a.startswith("--abstain=")),0))
for c in held:
    r=readings[c.id]
    if r.confidence<th: readings[c.id]=Reading(kind=r.kind, confidence=0.0)
t=Tally()
for c in held: tally(c, readings[c.id] if c.expect.get("date","*")=="*" else readings[c.id], t)
# kind-only cost (fields not predicted by the head -> don't count field invention)
right=sum((readings[c.id].kind in c.kinds) or (readings[c.id].confidence<0.4 and c.abstain_ok) for c in held)
junk=sum(readings[c.id].kind=="task" and readings[c.id].confidence>=0.4 and readings[c.id].kind not in c.kinds for c in held)
missed=sum(c.kinds[0] in {"move","cancel","venue"} and readings[c.id].kind not in c.kinds for c in held)
print(f"held-out kind {right}/{len(held)}  junk tasks {junk}  missed class changes {missed}")
json.dump({c.id:[readings[c.id].kind, readings[c.id].confidence] for c in held}, open("/tmp/head_readings.json","w"))
if "--v" in sys.argv:
    for c in held:
        r=readings[c.id]
        if r.kind not in c.kinds: print(" ", c.id, repr(c.text[:50]), r.kind, round(r.confidence,2), "want", c.kinds)

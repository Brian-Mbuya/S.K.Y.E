import sys,re,numpy as np
exec(open(__file__.rsplit("/",1)[0] + "/head_proto.py").read().split("use_mode =")[0])
from sklearn.model_selection import StratifiedKFold
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from scipy.sparse import hstack, csr_matrix
train=[(c.text,c.group,c.kinds[0]) for c in dev]+syn
T=np.array([t for t,_,_ in train],object); G=np.array([g for _,g,_ in train]); Y=np.array([k for *_,k in train])
conf=[];ok=[]
for tr,te in StratifiedKFold(5,shuffle=True,random_state=0).split(T,[y if (Y==y).sum()>=5 else "x" for y in Y]):
    cv=TfidfVectorizer(analyzer="char_wb",ngram_range=(2,5),sublinear_tf=True); wv=TfidfVectorizer(ngram_range=(1,2),sublinear_tf=True,token_pattern=r"[^\W_]+")
    f=lambda i,fit: hstack([(cv.fit_transform if fit else cv.transform)(T[i]),(wv.fit_transform if fit else wv.transform)(T[i]),csr_matrix(np.array([cues(t,g) for t,g in zip(T[i],G[i])],float))]).tocsr()
    clf=LogisticRegression(C=8,max_iter=3000,class_weight="balanced").fit(f(tr,True),Y[tr])
    P=clf.predict_proba(f(te,False))
    conf+=list(P.max(1)); ok+=list(clf.classes_[P.argmax(1)]==Y[te])
conf=np.array(conf);ok=np.array(ok)
for th in (0.6,0.7,0.8,0.85,0.9,0.95):
    m=conf>=th; print(th, f"covers {m.sum()}/{len(m)} precision {ok[m].mean():.3f}")

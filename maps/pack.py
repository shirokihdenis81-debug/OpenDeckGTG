import json,gzip,struct,sys,os,glob
CL=['motorway','motorway_link','trunk','trunk_link','primary','primary_link','secondary','secondary_link','tertiary','tertiary_link']
def zz(v): return (v<<1)^(v>>63)
def vint(b,v):
    while v>=0x80: b.append((v&0x7f)|0x80); v>>=7
    b.append(v)
def dp(pts,tol):
    if len(pts)<3: return pts
    keep=[False]*len(pts); keep[0]=keep[-1]=True; st=[(0,len(pts)-1)]
    while st:
        a,b=st.pop(); ax,ay=pts[a]; bx,by=pts[b]; dx=bx-ax; dy=by-ay; L=dx*dx+dy*dy
        md=-1;mi=-1
        for i in range(a+1,b):
            px,py=pts[i]
            if L==0: d=(px-ax)**2+(py-ay)**2
            else:
                t=((px-ax)*dx+(py-ay)*dy)/L; t=0 if t<0 else 1 if t>1 else t
                d=(ax+t*dx-px)**2+(ay+t*dy-py)**2
            if d>md: md=d;mi=i
        if md>tol*tol: keep[mi]=True; st+=[(a,mi),(mi,b)]
    return [p for p,k in zip(pts,keep) if k]
def pack(src,dst):
    d=json.load(open(src)); import math
    la0,lo0,la1,lo1=d['bbox']; cs=math.cos(math.radians((la0+la1)/2e5))
    strs={}; out=bytearray(); npts=0
    ways=[]
    for w in d['ways']:
        c=w['c']; la,lo=c[0],c[1]; pts=[(la,lo)]
        for i in range(2,len(c),2): la+=c[i]; lo+=c[i+1]; pts.append((la,lo))
        s=dp([(p[0],p[1]*cs) for p in pts],3.0)
        s=[(p[0],round(p[1]/cs)) for p in s]
        r=w.get('r') or ''
        ri=0
        if r: ri=strs.setdefault(r,len(strs)+1)
        ways.append((CL.index(w['h']),ri,s)); npts+=len(s)
    b=bytearray(b'OSR1'); b+=struct.pack('>i',len(strs))
    for s in strs:
        e=s.encode(); b+=struct.pack('>H',len(e))+e
    b+=struct.pack('>iiiii',la0,lo0,la1,lo1,len(ways))
    for h,ri,s in ways:
        b.append(h); vint(b,ri); vint(b,len(s)); pla,plo=0,0
        for la,lo in s: vint(b,zz(la-pla)); vint(b,zz(lo-plo)); pla,plo=la,lo
    with gzip.open(dst,'wb',6) as f: f.write(b)
    return len(ways),npts,(la0,lo0,la1,lo1)
if __name__=='__main__':
    print(pack(sys.argv[1],sys.argv[2]), os.path.getsize(sys.argv[2]))

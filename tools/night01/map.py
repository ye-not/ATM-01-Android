"""Pack already extracted Vnukovo XYZ protobuf tiles. Python standard library only."""
import gzip, hashlib, json, pathlib, sys, struct
from collections import defaultdict, Counter

def var(i):
    n = 0
    for bit in range(0,70,7):
        a = next(i)
        n |= (a & 127) << bit
        if a < 128: return n
    raise ValueError()

def fields(b):
    i = iter(b)
    while True:
        try: k = var(i)
        except StopIteration: break
        w = k & 7
        if w == 0: v = var(i)
        else:
            size = var(i) if w == 2 else {1:8,5:4}[w]
            v = bytes(next(i) for _ in range(size))
        yield k>>3,v

def enc(n):
    return bytes([n]) if n<128 else bytes([128|n&127])+enc(n>>7)

def field(k,v):
    return enc(k*8)+enc(v) if type(v)==int else enc(k*8+2)+enc(len(v))+v

def props(tags,keys,values):
    i=iter(tags)
    return dict(pairs(i,keys,values))

def pairs(i,keys,values):
    while True:
        try: k=var(i)
        except StopIteration: return
        yield keys[k],values[var(i)]

def layers(b):
    for k,data in fields(b):
        if k!=3: continue
        a=defaultdict(list)
        for tag,v in fields(data): a[tag].append(v)
        name=a[1][0].decode()
        keys=[s.decode() for s in a[3]]
        def value(raw):
            t,v=next(fields(raw))
            return v.decode() if t==1 else v
        vals=list(map(value,a[4]))
        for f in a[2]:
            obj=dict(fields(f))
            yield name,props(obj.get(2,b''),keys,vals),obj[3],obj[4],a[5][0]

def style(layer, p, z):
    kind=p.get("kind")
    if layer=="water": return "water"
    if layer=="boundaries" and kind in ("country","region","macroregion"): return "boundary"
    if layer=="places" and kind=="locality" and p.get("name"):
        return "place:"+p["name"][:48]
    if layer=="roads":
        if kind=="aeroway":
            if p.get("kind_detail")=="taxiway": return "taxiway"
        elif kind in ("major_road","highway"): return "roads"
        elif z>=11 and kind=="minor_road": return "minor"
    if layer=="landuse":
        if kind in ("wood","forest","park","nature_reserve"): return "land"
        if kind in ("residential","industrial","commercial"): return "urban"
        if kind=="apron" or p.get("kind_detail")=="apron": return "apron"
    if layer=="buildings" and z>=11: return "buildings"

def prepare(raw,z):
    groups=defaultdict(list)
    for layer,p,t,g,e in layers(raw):
        name=style(layer,p,z)
        if not name or (name.startswith('place:') and len(groups)>=24): continue
        if len(g)>16384: continue
        obj=field(3,t)+field(4,g)
        groups[name,e].append(field(2,obj))
    # Preserve the source's generalized paths. Prioritize hydrography and roads
    # over minor land parcels in dense tiles within the mobile decoder budget.
    buf=b''
    count=cost=0
    for (name,e),items in sorted(groups.items(),key=lambda kv:kv[0][0] in ('land','urban','buildings','minor')):
        payload=[]
        for item in sorted(items,key=len,reverse=True):
            if count>=3500 or cost+len(item)>94000: continue
            count+=1
            cost+=len(item)
            payload.append(item)
        if payload: buf+=field(3,field(15,2)+field(1,name.encode())+b''.join(payload)+field(5,e))
    return buf

if __name__=="__main__":
    import sqlite3
    d=pathlib.Path(sys.argv[1])
    out=pathlib.Path(sys.argv[2])
    tiles=sorted(d.glob('*-*-*.pbf'))
    assert len(tiles)==548
    db=sqlite3.connect(':memory:')
    db.execute('create table tiles(id text primary key, mvt blob not null) without rowid')
    for f in tiles:
        z=int(f.stem.split('-')[0])
        b=prepare(f.read_bytes(),z)
        db.execute('insert into tiles values(?,?)',(f.stem,gzip.compress(b,mtime=0)))
    db.commit()
    with sqlite3.connect(out) as dest: db.backup(dest)
    print(out.stat().st_size,hashlib.sha256(out.read_bytes()).hexdigest())

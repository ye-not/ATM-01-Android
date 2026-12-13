"""python3 tools/night01/catalog.py INPUT_DIRECTORY OUTPUT_DIRECTORY YYYY-MM-DD
Inputs: the six official CSVs from https://ourairports.com/data/ (Public Domain).
"""
import math, csv, hashlib, json, sqlite3, sys
from pathlib import Path
src,dest,date=Path(sys.argv[1]),Path(sys.argv[2]),sys.argv[3]
dest.mkdir(parents=True,exist_ok=True)
manifest={'source':'https://ourairports.com/data/','license':'Public Domain','prepared':date,'format':2,'sha256':{}}

def rows(name):
    f=src/(name+'.csv')
    manifest['sha256'][f.name]=hashlib.sha256(f.read_bytes()).hexdigest()
    with f.open(encoding='utf-8-sig',newline='') as stream:
        for record in csv.DictReader(stream):
            yield {k:v or None for k,v in record.items()}

def metres(ft):
    return float(ft)*0.3048 if ft else None

stats = manifest['validation'] = dict.fromkeys((
    'missing', 'invalid', 'out_of_bounds', 'mismatch', 'accepted',
    'length_ft', 'width_ft', 'frequency_mhz', 'frequency_khz', 'dme_frequency_khz'), 0)

def positive(row, field):
    raw = row.get(field)
    if raw is None:
        return None
    value = float(raw)
    if value > 0 and math.isfinite(value):
        return value
    stats[field] += 1
    return None

def geometry(row, length):
    coords = [row[end + '_' + axis + '_deg'] for end in ('le', 'he') for axis in ('latitude', 'longitude')]
    if None in coords:
        reason = 'missing'
    else:
        try:
            a, b, c, d = map(float, coords)
        except ValueError:
            reason = 'invalid'
        else:
            if not (abs(a) <= 90 and abs(c) <= 90 and abs(b) <= 180 and abs(d) <= 180):
                reason = 'invalid'
            else:
                x, y = math.radians(a), math.radians(c)
                h = math.sin((x-y)/2)**2 + math.cos(x)*math.cos(y)*math.sin(math.radians(b-d)/2)**2
                distance = 2 * 6371008.8 * math.asin(math.sqrt(min(h, 1)))
                if not 0 < distance <= 20000:
                    reason = 'out_of_bounds'
                elif length and abs(distance-length) > max(300, length/2):
                    reason = 'mismatch'
                else:
                    stats['accepted'] += 1
                    return a, b, c, d
    stats[reason] += 1
    return (None,) * 4

db=sqlite3.connect(':memory:')
db.executescript("""
CREATE TABLE sites(id INTEGER PRIMARY KEY, ident TEXT, kind TEXT, name TEXT, lat REAL, lon REAL,
 elev REAL, country TEXT, region TEXT, city TEXT, icao TEXT, iata TEXT, service TEXT, freq REAL, dme REAL, channel TEXT, terms TEXT);
CREATE TABLE strips(id INTEGER PRIMARY KEY, site INTEGER, a TEXT,b TEXT,lat1 REAL,lon1 REAL,lat2 REAL,lon2 REAL,
 length REAL,width REAL,surface TEXT,closed INTEGER,offset1 REAL,offset2 REAL);
CREATE TABLE radio(id INTEGER PRIMARY KEY,site INTEGER,role TEXT,description TEXT,mhz REAL);
""")
countries={r['code']:r['name'] for r in rows('countries')}
regions={r['code']:r['name'] for r in rows('regions')}
for nav in (False,True):
    for r in rows('navaids' if nav else 'airports'):
        country=countries.get(r['iso_country'],r['iso_country'])
        terms=' '.join(filter(None,[r.get(k) for k in ('ident','icao_code','iata_code','name','municipality','iso_country','keywords')]+[country])).lower()
        db.execute('INSERT INTO sites VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)',(
            int(r['id'])*(-1 if nav else 1),r['ident'],r['type'],r['name'],r['latitude_deg'],r['longitude_deg'],
            metres(r['elevation_ft']),country,regions.get(r.get('iso_region')),r.get('municipality'),r.get('icao_code'),
            r.get('iata_code'),r.get('scheduled_service'),positive(r,'frequency_khz'),positive(r,'dme_frequency_khz'),r.get('dme_channel'),terms if not nav else None))
for r in rows('runways'):
    length = metres(positive(r,'length_ft'))
    db.execute('INSERT INTO strips VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)',(
        r['id'],r['airport_ref'],r['le_ident'],r['he_ident'],*geometry(r, length),length,metres(positive(r,'width_ft')),r['surface'],r['closed'],
        metres(r['le_displaced_threshold_ft']),metres(r['he_displaced_threshold_ft'])))
for r in rows('airport-frequencies'):
    db.execute('INSERT INTO radio VALUES(?,?,?,?,?)',(r['id'],r['airport_ref'],r['type'],r['description'],positive(r,'frequency_mhz')))
db.executescript('CREATE INDEX lat ON sites(lat); CREATE INDEX thresholds ON strips(site); CREATE INDEX stations ON radio(site);')
manifest['counts']={q:db.execute('SELECT count(*) FROM '+q).fetchone()[0] for q in ('sites WHERE id>0','strips','radio','sites WHERE id<0')}
path=dest/'air.db'
with sqlite3.connect(path) as output: db.backup(output)
(dest/'air.sha256').write_text(hashlib.sha256(path.read_bytes()).hexdigest()+'\n')
(dest/'air.json').write_text(json.dumps(manifest,indent=2)+'\n')
print(stats)
print(manifest['counts'],path.stat().st_size)
for row in db.execute("select ident,icao,iata,kind from sites where ident in ('UUWW','UUEE','UUDD','EGLL','KSQL')"): print(row)
print(db.execute('select kind,count(*) from sites where id<0 group by kind').fetchall())

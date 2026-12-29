#!/usr/bin/env python3
# play-services-auth-এর transitive dependency তালিকা বের করার সাহায্যকারী (build-এ লাগে না)।
import urllib.request, xml.etree.ElementTree as ET, json, re
NS = {'m': 'http://maven.apache.org/POM/4.0.0'}
repos = ['https://dl.google.com/dl/android/maven2', 'https://repo.maven.apache.org/maven2']
cache = {}

def pom(g, a, v):
    if (g, a, v) in cache:
        return cache[(g, a, v)]
    path = g.replace('.', '/') + f'/{a}/{v}/{a}-{v}.pom'
    for r in repos:
        try:
            data = urllib.request.urlopen(f'{r}/{path}', timeout=20).read()
            cache[(g, a, v)] = (r, ET.fromstring(data))
            return cache[(g, a, v)]
        except Exception:
            pass
    cache[(g, a, v)] = (None, None)
    return cache[(g, a, v)]

def txt(e, t):
    x = e.find(f'm:{t}', NS)
    return x.text.strip() if x is not None and x.text else None

def vkey(v):
    return [(0, int(x)) if x.isdigit() else (1, x) for x in re.split(r'[.\-]', v)]

selected = {('com.google.android.gms', 'play-services-auth'): '21.3.0'}
for iteration in range(8):
    constraints = {}
    for (g, a), v in list(selected.items()):
        repo, root = pom(g, a, v)
        if root is None:
            print('MISSING', g, a, v)
            continue
        props = {}
        pe = root.find('m:properties', NS)
        if pe is not None:
            for c in pe:
                props[c.tag.split('}')[1]] = c.text
        props.update({'project.version': v, 'pom.version': v})
        deps = root.find('m:dependencies', NS)
        if deps is None:
            continue
        for d in deps.findall('m:dependency', NS):
            dg, da, dv = txt(d, 'groupId'), txt(d, 'artifactId'), txt(d, 'version')
            scope = txt(d, 'scope') or 'compile'
            if scope in ('test', 'provided', 'system') or txt(d, 'optional') == 'true':
                continue
            if dv and dv.startswith('${'):
                dv = props.get(dv[2:-1])
            if dv and dv.startswith('['):
                dv = dv.strip('[]').split(',')[0]
            if not dv or '${' in dv:
                continue
            if (dg, da) == ('org.jetbrains.kotlin', 'kotlin-stdlib') or dg == 'org.jetbrains':
                continue
            constraints.setdefault((dg, da), []).append(dv)
    changed = False
    for k, vs in constraints.items():
        best = max(vs, key=vkey)
        if k not in selected or vkey(best) > vkey(selected[k]):
            selected[k] = best
            changed = True
    print('iter', iteration, 'selected', len(selected), 'changed', changed)
    if not changed:
        break

for (g, a), v in sorted(selected.items()):
    repo, root = pom(g, a, v)
    p = (txt(root, 'packaging') or 'jar') if root is not None else '?'
    print(f'{g}:{a}:{v}:{p}')

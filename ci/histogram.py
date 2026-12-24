"""Class histogram of a heap dump: python3 ci/histogram.py app.hprof [mapping.txt]"""
import collections, re, struct, sys
data = open(sys.argv[1], 'rb').read()
names = {}
if len(sys.argv) > 2:
    for l in open(sys.argv[2], encoding='utf-8'):
        m = re.match(r'(\S+) -> (\S+):$', l)
        if m:
            names[m.group(2)] = m.group(1)
pos = data.index(b'\0') + 1
ids = struct.unpack_from('>I', data, pos)[0]
pos += 12
I = '>I' if ids == 4 else '>Q'
strings, classes, size, count, total, arrays = {}, {}, {}, collections.Counter(), collections.Counter(), collections.Counter()
width = {2: ids, 4: 1, 5: 2, 6: 4, 7: 8, 8: 1, 9: 2, 10: 4, 11: 8}
prim = {4: 'boolean[]', 5: 'char[]', 6: 'float[]', 7: 'double[]', 8: 'byte[]', 9: 'short[]', 10: 'int[]', 11: 'long[]'}
u = lambda p: struct.unpack_from(I, data, p)[0]
roots = {0xFF: ids, 0x01: 2 * ids, 0x02: ids + 8, 0x03: ids + 8, 0x04: ids + 4, 0x05: ids, 0x06: ids + 4, 0x07: ids, 0x08: ids + 8,
         0x89: ids, 0x8a: ids, 0x8b: ids, 0x8c: ids, 0x8d: ids, 0x8e: ids + 8, 0x90: ids}
n = len(data)
while pos < n:
    tag, _, length = struct.unpack_from('>BII', data, pos)
    pos += 9
    end = pos + length
    if tag == 1:
        strings[u(pos)] = data[pos + ids:end].decode('utf-8', 'replace')
    elif tag == 2:
        classes[u(pos + 4)] = u(pos + 8 + ids)
    elif tag in (0x0C, 0x1C):
        p = pos
        while p < end:
            t = data[p]
            p += 1
            if t == 0xFE:
                p += 4 + ids
            elif t == 0xC3:
                p += ids + 4 + 1
            elif t in roots:
                p += roots[t]
            elif t == 0x20:
                c = u(p)
                size[c] = struct.unpack_from('>I', data, p + 7 * ids + 4)[0]
                p += 7 * ids + 8
                k = struct.unpack_from('>H', data, p)[0]
                p += 2
                for _ in range(k):
                    p += 3 + width[data[p + 2]]
                k = struct.unpack_from('>H', data, p)[0]
                p += 2
                for _ in range(k):
                    p += ids + 1 + width[data[p + ids]]
                k = struct.unpack_from('>H', data, p)[0]
                p += 2 + k * (ids + 1)
            elif t == 0x21:
                c = u(p + ids + 4)
                k = struct.unpack_from('>I', data, p + 2 * ids + 4)[0]
                count[c] += 1
                total[c] += k
                p += 2 * ids + 8 + k
            elif t == 0x22:
                k = struct.unpack_from('>I', data, p + ids + 4)[0]
                c = u(p + ids + 8)
                count[c] += 1
                total[c] += k * ids
                p += 2 * ids + 8 + k * ids
            elif t == 0x23:
                k, e = struct.unpack_from('>IB', data, p + ids + 4)
                arrays[prim[e]] += 1
                total[prim[e]] += k * width[e]
                p += ids + 9 + k * width[e]
            else:
                raise SystemExit(f'unknown record {t:#x} at {p}')
    pos = end
def name(c):
    if isinstance(c, str):
        return c
    s = strings.get(classes.get(c), '?').replace('/', '.')
    return names.get(s, s)
print('bytes      count   class')
for c, b in total.most_common(45):
    print(f'{b:10d} {count[c] or arrays[c]:7d}  {name(c)}')
print('counts of screens and web views')
for c in count:
    s = name(c)
    if re.search(r'(MainActivity|WebView|AdView|ComposeView|AndroidComposeView|DialogWrapper|Bitmap|ViewRootImpl|AdManager\w*)$', s):
        print(f'{count[c]:7d}  {s}')

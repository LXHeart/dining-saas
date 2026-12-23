#!/usr/bin/env python3
"""提取当前 Java Controller 的直接映射。仅标准库，不连接服务或数据库。

不是 Spring 运行时路由扫描：不处理继承、组合注解、动态路由与 WebSocket。
遇到映射表达式/多路径等当前提取器不支持的形式，直接失败，避免静默漏计。
"""
from pathlib import Path
import argparse
import difflib
import re
import sys

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'dining-saas/src/main/java'
OUT = ROOT / 'docs/api/接口路由.generated.md'

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--check', action='store_true',
                    help='只比较当前路由快照；不写文件，缺失或有差异时退出 1')
args = parser.parse_args()


def clean(text):
    text = re.sub(r'/\*.*?\*/', lambda m: '\n' * m[0].count('\n'), text, flags=re.S)
    return re.sub(r'^[ \t]*//.*$', '', text, flags=re.M)


def literal(args):
    if args is None or not args.strip():
        return ''
    match = re.fullmatch(r'\s*(?:(?:value|path)\s*=\s*)?"([^"\n]*)"\s*'
                         r'(?:,\s*(?:consumes|produces)\s*=\s*[\w.]+\s*)*', args)
    if not match:
        raise ValueError('Unsupported mapping: ' + args)
    return match[1]


rows = []
for p in sorted(SOURCE.rglob('*.java')):
    text = clean(p.read_text())
    if '@RestController' not in text:
        continue
    cls = re.search(r'\bclass\s+(\w+)', text)
    if not cls:
        raise ValueError(str(p))
    mappings = list(re.finditer(r'@(Request|Get|Post|Put|Delete|Patch)Mapping\b(?:\s*\(([^)]*)\))?', text))
    base = ''
    for m in mappings:
        if m.start() < cls.start():
            assert m[1] == 'Request'
            base = literal(m[2])
    for i, m in enumerate(mappings):
        if m.start() < cls.start():
            continue
        method = m[1].upper()
        if method == 'REQUEST':
            raise ValueError('Method-level RequestMapping needs explicit support: ' + str(p))
        route = (base.rstrip('/') + '/' + literal(m[2]).lstrip('/')).rstrip('/') or '/'
        end = mappings[i+1].start() if i+1 < len(mappings) else len(text)
        body = text[m.end():end]
        permission = re.search(r'@RequirePermission\("([^"]+)"\)', body)
        idem = re.search(r'@Idempotent\(([^)]*)\)', body)
        line = text[:m.start()].count('\n') + 1
        path = '../../' + str(p.relative_to(ROOT))
        rows.append((method, route, permission[1] if permission else '—',
                     idem[1].replace('|', '\\|') if idem else '—', cls[1], path, line))

if len({(r[0], r[1]) for r in rows}) != len(rows):
    raise ValueError('Duplicate method/path mappings')
lines = ['# Controller 路由快照（自动生成）', '',
         '运行 `python3 docs/tools/inventory.py` 更新；`python3 docs/tools/inventory.py --check` 只读检查漂移（有差异退出 1）。由当前工作区源码提取；不代表真实支付或端到端验收通过。', '',
         f'共 **{len(rows)}** 个直接 HTTP 方法/路径映射。权限/幂等列只记录方法上的显式注解，`—` 不表示免鉴权或业务无幂等。', '',
         '不计 WebSocket；原规划的 K08 不应按 HTTP 接口计数。原有 170 个编号是产品规划口径，不能与本表机械等同。', '',
         '| 方法 | 路径 | 方法权限注解 | 方法幂等注解 | 代码位置 |',
         '|---|---|---|---|---|']
for method, route, perm, idem, cls, path, line in sorted(rows, key=lambda r:(r[1],r[0])):
    lines.append(f'| {method} | `{route}` | `{perm}` | `{idem}` | [{cls}:{line}]({path}#L{line}) |')
expected = ('\n'.join(lines) + '\n').encode('utf-8')
if args.check:
    current = OUT.read_bytes() if OUT.exists() else None
    if current != expected:
        print(f'OUT-OF-DATE: {OUT.relative_to(ROOT)}; '
              f'{len(rows)} mappings from current controllers; no files written', file=sys.stderr)
        if current is None:
            print('Snapshot is missing', file=sys.stderr)
        else:
            sys.stderr.writelines(difflib.unified_diff(
                current.decode('utf-8').splitlines(keepends=True),
                expected.decode('utf-8').splitlines(keepends=True),
                fromfile=str(OUT.relative_to(ROOT)), tofile='current controller output'))
        print('Run: python3 docs/tools/inventory.py', file=sys.stderr)
        raise SystemExit(1)
    print(f'OK: {len(rows)} mappings; {OUT.relative_to(ROOT)} is current; no files written')
else:
    OUT.write_bytes(expected)
    print(f'{len(rows)} mappings -> {OUT.relative_to(ROOT)}')

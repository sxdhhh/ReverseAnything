#!/usr/bin/env python3
"""
核对项目里调用的每个 miuix 组件，其**命名参数**是否在真实签名里存在。

为什么需要这一步：
  - check_sources.py 只查括号 / Material3 / 图标名
  - check_miuix_api.py 只查组件与字段是否存在
  - 但「组件存在、参数名写错」编译照样失败（Kotlin 命名参数严格匹配）

## 为什么用扫描器而不是正则

第一版我用正则 `fun (\\w+)\\((.*?)\\)` 提取签名，结果产生 15 处**误报**：
`SmallTopAppBar` 的 `navigationIcon: @Composable () -> Unit` 里有一对
嵌套括号，非贪婪正则在那里就断了，后面的 `actions` 等参数全被截掉。

所以改成**括号深度扫描**：找到 `fun name(` 后逐字符前进，
维护 depth，直到 depth 归零才是真正的参数表结束。

## 自检

`sigs` 收集完后先跑 SANITY 检查（我实际依赖的关键签名必须含特定参数），
不通过直接 rc=2 —— 避免「解析器坏了但报告说通过」这种假绿。
"""
import os
import pathlib
import re
import sys

MIUIX = pathlib.Path(os.environ.get('MIUIX_ROOT', '/root/repos/miuix'))
SRC = pathlib.Path(__file__).resolve().parent.parent / 'app/src/main/java'

sigs = {}


def split_top_level(blob):
    """按顶层逗号切分（跳过嵌套 () [] {} 与字符串字面量）。"""
    parts, cur, depth = [], [], 0
    in_str = False
    i = 0
    while i < len(blob):
        ch = blob[i]
        if in_str:
            if ch == chr(92):  # 反斜杠
                cur.append(ch)
                if i + 1 < len(blob):
                    cur.append(blob[i + 1])
                    i += 2
                    continue
            elif ch == '"':
                in_str = False
            cur.append(ch)
            i += 1
            continue
        if ch == '"':
            in_str = True
            cur.append(ch)
        elif ch in '([{':
            depth += 1
            cur.append(ch)
        elif ch in ')]}':
            depth -= 1
            cur.append(ch)
        elif ch == ',' and depth == 0:
            parts.append(''.join(cur))
            cur = []
        else:
            cur.append(ch)
        i += 1
    parts.append(''.join(cur))
    return parts


def parse_params(blob):
    """从参数表提取参数名（去注解、去 default 值）。"""
    names = set()
    for raw in split_top_level(blob):
        raw = raw.strip()
        if not raw or raw.startswith('//') or raw.startswith('*'):
            continue
        raw = re.sub(r'//.*$', '', raw).strip()
        # 去注解（可能带括号参数）
        while raw.startswith('@'):
            raw = raw[1:]
            m = re.match(r'[\w.]+', raw)
            if not m:
                break
            raw = raw[m.end():].lstrip()
            if raw.startswith('('):
                d = 0
                for idx, c in enumerate(raw):
                    if c == '(':
                        d += 1
                    elif c == ')':
                        d -= 1
                        if d == 0:
                            raw = raw[idx + 1:].lstrip()
                            break
        m = re.match(r'(?:vararg\s+)?(\w+)\s*:', raw)
        if m:
            names.add(m.group(1))
    return names


def collect(path):
    text = path.read_text(encoding='utf-8')
    pat = (
        r'(?:@Composable\s+)?(?:internal\s+|public\s+|private\s+)?'
        r'(?:inline\s+|expect\s+|actual\s+)?fun\s+(?:<[^>]*>\s*)?'
        r'(?:[\w.]+\.)?(\w+)\s*\('
    )
    for m in re.finditer(pat, text):
        name = m.group(1)
        start = m.end()
        depth, i = 1, start
        while i < len(text) and depth > 0:
            if text[i] == '(':
                depth += 1
            elif text[i] == ')':
                depth -= 1
            i += 1
        sigs.setdefault(name, set()).update(parse_params(text[start:i - 1]))


for f in (MIUIX / 'miuix-ui/src').rglob('*.kt'):
    collect(f)
for f in (MIUIX / 'miuix-nav/src').rglob('*.kt'):
    collect(f)

SANITY = {
    'SmallTopAppBar': {'title', 'actions', 'navigationIcon', 'color'},
    'Switch': {'checked', 'onCheckedChange', 'enabled'},
    'TextField': {'value', 'onValueChange', 'label', 'singleLine'},
    'NavDisplay': {'backStack', 'effects', 'onBack'},
    'NavigationBarItem': {'selected', 'onClick', 'icon', 'label'},
    'Card': {'modifier', 'colors', 'content'},
    'Scaffold': {'topBar', 'containerColor', 'content'},
    'IconButton': {'onClick', 'content'},
    'Text': {'text', 'color', 'fontWeight'},
    'CircularProgressIndicator': {'modifier'},
    'Surface': {'color', 'content'},
}

bad = []
for comp, want in SANITY.items():
    got = sigs.get(comp, set())
    missing = want - got
    if missing:
        bad.append(f'{comp} 缺 {sorted(missing)}，实际 {sorted(got)}')

if bad:
    print('解析器自检失败，结果不可信：')
    for b in bad:
        print('  -', b)
    sys.exit(2)
print(f'签名收集完成：{len(sigs)} 个函数；解析器自检通过')

MIUIX_COMPONENTS = set(SANITY) | {
    'CardDefaults', 'NavigationBar', 'SmallTitle', 'TextButton', 'NavDisplayEffects',
}

problems, checked = [], 0
for f in SRC.rglob('*.kt'):
    text = f.read_text(encoding='utf-8')
    for comp in MIUIX_COMPONENTS:
        for m in re.finditer(rf'(?<![\w.]){comp}\s*\(', text):
            start = m.end()
            depth, i = 1, start
            while i < len(text) and depth > 0:
                if text[i] == '(':
                    depth += 1
                elif text[i] == ')':
                    depth -= 1
                i += 1
            blob = text[start:i - 1]
            known = sigs.get(comp, set())
            if not known:
                continue
            for a in split_top_level(blob):
                a = a.strip()
                if not a or a.startswith('//'):
                    continue
                mm = re.match(r'(\w+)\s*=(?!=)', a)
                if mm:
                    checked += 1
                    if mm.group(1) not in known:
                        line = text.count('\n', 0, m.start()) + 1
                        problems.append(
                            f'{f.relative_to(SRC)}:{line} {comp}(...) 无参数 `{mm.group(1)}`'
                        )

print(f'检查了 {checked} 个命名参数')
if problems:
    print(f'\n发现 {len(problems)} 处不匹配：')
    for p in problems:
        print('  -', p)
    sys.exit(1)
print('全部参数名核对通过')
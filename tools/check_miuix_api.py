#!/usr/bin/env python3
"""
核对项目里用到的所有 miuix 组件与 colorScheme 字段是否真实存在。

这类错误（字段名拼错、组件签名不对）静态检查抓不到，只有编译器能发现。
所以这一步在构建前就把问题筛出来。
"""
import os
import pathlib
import re
import sys

MIUIX = pathlib.Path(os.environ.get('MIUIX_ROOT', '/root/repos/miuix'))
SRC = pathlib.Path(__file__).resolve().parent.parent / 'app/src/main/java'

problems = []

# ── 1. colorScheme 字段核对 ─────────────────────────────────────
colors_kt = MIUIX / 'miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/theme/Colors.kt'
if colors_kt.exists():
    text = colors_kt.read_text(encoding='utf-8')
    # Colors 是 class（字段用 val 或 var），缩进 4 空格
    fields = set(re.findall(r'^\s{4}(?:val|var) (\w+):', text, re.M))
    # 兜底：data class 里的构造参数形式 `    name: Type`
    fields |= set(re.findall(r'^\s{4}(\w+):\s+\w+,', text, re.M))
    used = set()
    for f in SRC.rglob('*.kt'):
        for m in re.finditer(r'colorScheme\.(\w+)', f.read_text(encoding='utf-8')):
            used.add(m.group(1))
    missing = used - fields
    if missing:
        problems.append(f'colorScheme 不存在的字段: {sorted(missing)}')
    print(f'colorScheme: 项目用了 {len(used)} 个字段, miuix 定义 {len(fields)} 个')
    if missing:
        print(f'  ❌ 不存在: {sorted(missing)}')
    else:
        print('  ✅ 全部存在')
else:
    print('找不到 Colors.kt，跳过字段核对')

# ── 2. miuix 组件函数核对 ──────────────────────────────────────
# 组件在 miuix-ui 的 basic/ 下
basic = MIUIX / 'miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/basic'
if basic.exists():
    defined = set()
    for f in basic.rglob('*.kt'):
        t = f.read_text(encoding='utf-8')
        # fun / object / class / interface 都算定义
        # 注意：`fun RowScope.NavigationBarItem(` 这种**扩展函数**要单独匹配，
        # 否则 `(\w+)\(` 会去吃 `RowScope` 后面的点，漏掉真实名字。
        for m in re.finditer(r'^(?:@Composable\s+)?(?:internal\s+|public\s+)?fun (?:<[^>]+>\s+)?(?:[\w.]+\.)?(\w+)\(', t, re.M):
            defined.add(m.group(1))
        for m in re.finditer(r'^(?:internal\s+|public\s+)?(?:data\s+)?(?:class|object|interface) (\w+)', t, re.M):
            defined.add(m.group(1))
    # 项目里用 `top.yukonga.miuix.kmp.basic.X` 或 import X
    used_components = set()
    for f in SRC.rglob('*.kt'):
        t = f.read_text(encoding='utf-8')
        for m in re.finditer(r'import top\.yukonga\.miuix\.kmp\.basic\.(\w+)', t):
            used_components.add(m.group(1))
        # 全限定名调用
        for m in re.finditer(r'top\.yukonga\.miuix\.kmp\.basic\.(\w+)\s*\(', t):
            used_components.add(m.group(1))
    # SmallTitle / TextButton 等在别处
    missing = used_components - defined
    if missing:
        problems.append(f'basic 组件不存在: {sorted(missing)}')
    print(f'basic 组件: 项目用了 {len(used_components)} 个')
    if missing:
        print(f'  ❌ 不存在: {sorted(missing)}')
    else:
        print('  ✅ 全部存在')
else:
    print('找不到 basic 目录，跳过组件核对')

# ── 3. 导航组件核对 ───────────────────────────────────────────
nav = MIUIX / 'miuix-nav/src'
if nav.exists():
    defined = set()
    for f in nav.rglob('*.kt'):
        t = f.read_text(encoding='utf-8')
        # fun / inline fun / expect fun / actual fun（含泛型与接收者前缀）
        for m in re.finditer(r'^(?:@Composable\s+)?(?:internal\s+|public\s+)?(?:inline\s+|expect\s+|actual\s+)?fun (?:<[^>]+>\s+)?(?:[\w.]+\.)?(\w+)\(', t, re.M):
            defined.add(m.group(1))
        # class / object / interface（含成员函数——脚本用「类体内缩进的 fun」再扫一遍，
        # 这样 entry 这种 NavEntryBuilder 的成员函数也能被算进定义集合）
        for m in re.finditer(r'^(?:internal\s+|public\s+)?(?:data\s+|sealed\s+)?(?:class|object|interface) (\w+)', t, re.M):
            defined.add(m.group(1))
        # 类体内的成员函数（缩进 4+ 空格）
        for m in re.finditer(r'^\s{4,}(?:inline\s+|expect\s+|actual\s+)?fun (?:<[^>]+>\s+)?(?:[\w.]+\.)?(\w+)\(', t, re.M):
            defined.add(m.group(1))
        for m in re.finditer(r'^(?:internal\s+|public\s+)?typealias (\w+)', t, re.M):
            defined.add(m.group(1))
    used = set()
    for f in SRC.rglob('*.kt'):
        t = f.read_text(encoding='utf-8')
        for m in re.finditer(r'import top\.yukonga\.miuix\.kmp\.nav\.core\.(\w+)', t):
            used.add(m.group(1))
    missing = used - defined
    if missing:
        problems.append(f'nav 组件不存在: {sorted(missing)}')
    print(f'nav 组件: 项目用了 {len(used)} 个: {sorted(used)}')
    if missing:
        print(f'  ❌ 不存在: {sorted(missing)}')
    else:
        print('  ✅ 全部存在')

# ── 4. 输出 ─────────────────────────────────────────────────────
print()
if problems:
    print(f'发现 {len(problems)} 类问题：')
    for p in problems:
        print('  -', p)
    sys.exit(1)
print('全部核对通过')
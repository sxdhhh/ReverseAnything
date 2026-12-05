#!/usr/bin/env python3
"""
核对 build.gradle.kts 里所有 `libs.XXX.YYY` 引用是否在版本目录中存在。

## 版本目录访问器规则（关键）

toml 里的库条目名用连字符：`androidx-core-ktx`
生成的访问器把连字符换成点号：`libs.androidx.core.ktx`

所以不能拿 `libs.androidx` 去匹配 toml 里是否有叫 `androidx` 的条目，
而是要：把 toml 条目名按 `-` 切成段，得到「合法访问器前缀集合」。

插件用独立命名空间：`libs.plugins.android.application`
对应 toml `[plugins]` 下的 `android-application`。

## 检查范围
根 build.gradle.kts（插件声明）+ app/build.gradle.kts（依赖与插件）。
"""
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parent.parent
TOML = ROOT / 'gradle/libs.versions.toml'
text = TOML.read_text(encoding='utf-8')

# 解析 [libraries] 与 [plugins] 段的条目名
lib_keys, plugin_keys = [], []
section = None
for line in text.splitlines():
    if line.strip().startswith('[') and line.strip().endswith(']'):
        section = line.strip()
        continue
    if not line.strip() or line.strip().startswith('#'):
        continue
    m = re.match(r'^([a-z0-9-]+)\s*=', line)
    if not m:
        continue
    name = m.group(1)
    if section == '[libraries]':
        lib_keys.append(name)
    elif section == '[plugins]':
        plugin_keys.append(name)

# 构造合法的访问器集合（连字符转点号），并包含所有前缀
valid_lib = set()
for k in lib_keys:
    parts = k.split('-')
    acc = ''
    for p in parts:
        acc = (acc + '.' + p) if acc else p
        valid_lib.add(acc)

valid_plugin = set()
for k in plugin_keys:
    parts = k.split('-')
    acc = 'plugins'
    for p in parts:
        acc = acc + '.' + p
        valid_plugin.add(acc)

valid = valid_lib | valid_plugin
print(f'[libraries] {len(lib_keys)} 条，[plugins] {len(plugin_keys)} 条')

# 扫描两个 build 文件
problems = []
scanned = 0
for rel in ['build.gradle.kts', 'app/build.gradle.kts']:
    f = ROOT / rel
    if not f.exists():
        continue
    src = f.read_text(encoding='utf-8')
    # 逐行扫，跳过注释行（注释里出现的 libs.xxx 只是文档，不是真实引用）
    offset = 0
    for raw_line in src.splitlines(keepends=True):
        stripped = raw_line.lstrip()
        if stripped.startswith('//') or stripped.startswith('*') or stripped.startswith('/*'):
            offset += len(raw_line)
            continue
        # 去掉行尾注释再扫
        code = raw_line.split('//', 1)[0]
        for m in re.finditer(r'libs\.([a-z0-9_.]+)', code):
            ref = m.group(1)
            scanned += 1
            if ref in valid or any(ref == v[:len(ref)] and len(v) > len(ref) for v in valid):
                continue
            line = src.count('\n', 0, offset + m.start()) + 1
            problems.append(f'{rel}:{line}: libs.{ref}')
        offset += len(raw_line)

print(f'扫描了 {scanned} 处 libs.* 引用')
if problems:
    print(f'\n发现 {len(problems)} 处无法解析的引用：')
    for p in problems:
        print('  -', p)
    exit(1)
print('全部引用都能在版本目录中解析')

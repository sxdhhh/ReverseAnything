#!/usr/bin/env python3
"""
WebInject MCP / Reverse Anything 的静态护栏。

CI 在 build 之前先跑这个，能在不依赖 Gradle 的前提下抓住几类高频错误：

1. Kotlin 括号/花括号不平衡（写入被截断的典型症状）
2. 调用了 miuix 里不存在的 API（图标名 / 组件名）
3. 混用 Material3 组件（用户要求「完全 Miuix」）

设计原则：**只报确定的问题**，不做风格检查，不误报。
"""
import os
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / "app/src/main/java"

errors: list[str] = []
warnings: list[str] = []


def check_balanced(path: pathlib.Path) -> None:
    """括号/花括号平衡（跳过字符串与注释，简单状态机）。"""
    text = path.read_text(encoding="utf-8", errors="ignore")
    stack = []
    pairs = {")": "(", "}": "{", "]": "["}
    i, n = 0, len(text)
    in_line_comment = False
    in_block_comment = False
    in_string = False
    in_char = False
    while i < n:
        c = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if in_line_comment:
            if c == "\n":
                in_line_comment = False
            i += 1
            continue
        if in_block_comment:
            if c == "*" and nxt == "/":
                in_block_comment = False
                i += 2
                continue
            i += 1
            continue
        if in_string:
            if c == "\\":
                i += 2
                continue
            if c == '"':
                in_string = False
            i += 1
            continue
        if in_char:
            if c == "\\":
                i += 2
                continue
            if c == "'":
                in_char = False
            i += 1
            continue
        if c == "/" and nxt == "/":
            in_line_comment = True
            i += 2
            continue
        if c == "/" and nxt == "*":
            in_block_comment = True
            i += 2
            continue
        if c == '"':
            in_string = True
            i += 1
            continue
        if c == "'":
            in_char = True
            i += 1
            continue
        if c in "({[":
            stack.append((c, i))
        elif c in ")}]":
            if not stack:
                line = text.count("\n", 0, i) + 1
                errors.append(f"{path.relative_to(ROOT)}:{line} 多余的 {c}")
                return
            open_c, pos = stack.pop()
            if open_c != pairs[c]:
                line = text.count("\n", 0, i) + 1
                errors.append(f"{path.relative_to(ROOT)}:{line} 括号不匹配：{open_c} vs {c}")
                return
        i += 1
    if stack:
        open_c, pos = stack[-1]
        line = text.count("\n", 0, pos) + 1
        errors.append(f"{path.relative_to(ROOT)}:{line} 未闭合的 {open_c}")


def check_no_material3(path: pathlib.Path) -> None:
    """用户要求完全 Miuix。禁掉 Material3 组件（icons 库除外）。"""
    text = path.read_text(encoding="utf-8", errors="ignore")
    for m in re.finditer(r"androidx\.compose\.material3\.(\w+)", text):
        line = text.count("\n", 0, m.start()) + 1
        errors.append(
            f"{path.relative_to(ROOT)}:{line} 混入 Material3：{m.group(0)}（本项目要求全 Miuix）"
        )


def check_miuix_icons(path: pathlib.Path) -> None:
    """校验 MiuixIcons.Regular.X 的 X 是否在真实图标清单里。"""
    icons_dir = pathlib.Path(os.environ.get('MIUIX_ROOT', '/root/repos/miuix')) / 'miuix-icons/src/commonMain/kotlin/top/yukonga/miuix/kmp/icon/extended'
    if not icons_dir.exists():
        warnings.append("找不到 miuix 图标源码目录，跳过图标校验")
        return
    valid = {p.stem for p in icons_dir.glob("*.kt")}
    text = path.read_text(encoding="utf-8", errors="ignore")
    for m in re.finditer(r"MiuixIcons\.Regular\.(\w+)", text):
        name = m.group(1)
        if name not in valid:
            line = text.count("\n", 0, m.start()) + 1
            errors.append(
                f"{path.relative_to(ROOT)}:{line} 图标 MiuixIcons.Regular.{name} 不存在"
            )


def main() -> int:
    kt_files = sorted(SRC.rglob("*.kt"))
    if not kt_files:
        print("没有找到 Kotlin 源文件")
        return 1

    for f in kt_files:
        check_balanced(f)
        check_no_material3(f)
        check_miuix_icons(f)

    print(f"检查了 {len(kt_files)} 个 Kotlin 文件")
    for w in warnings:
        print(f"[WARN] {w}")
    if errors:
        print(f"\n发现 {len(errors)} 个问题：")
        for e in errors:
            print(f"  - {e}")
        return 1
    print("全部通过")
    return 0


if __name__ == "__main__":
    sys.exit(main())
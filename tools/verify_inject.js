#!/usr/bin/env node
/**
 * 验证 inject.js：语法检查 + Java↔JS 契约核对。
 *
 * ## 上一版为什么误报（记录教训）
 *
 * 上一版用正则 `__ewi\.([A-Za-z]+)\s*=` 找 JS 暴露的方法，
 * 结果只匹配到 `__ewi.start =` 这类赋值，报「6 个方法全部缺失」。
 *
 * 实际 `window.__ewi` 是**对象字面量**：
 *     window.__ewi = { snapshot: function () {...}, click: function () {...} }
 * 属性名后面是冒号不是等号，正则完全没命中。
 *
 * 教训：**验证工具本身也会错**。工具报错时必须回源码确认，
 * 不能直接拿工具结论去改代码 —— 那会把正确的东西改坏。
 *
 * 正确做法：定位 `window.__ewi = {` 之后的花括号块，
 * 在里面提取顶层属性名。
 */
const fs = require('fs');
const path = require('path');

// ⚠️ 路径必须从脚本自身位置推导：CI 上代码在 /home/runner/work/...，
// 硬编码 /root/WebInjectMCP 会直接 EACCES/NotFound（2026-12-06 CI 实测）。
const ROOT = path.resolve(__dirname, '..');
const TPL = path.join(ROOT, 'app/src/main/assets/inject.js');
let src = fs.readFileSync(TPL, 'utf8');

const SUBS = {
  __REV__: '1',
  __ERUDA_CDN__: "'https://cdn.jsdelivr.net/npm/eruda@3.4.1/eruda.min.js'",
  __INJECT_ERUDA__: 'true',
  __SHOW_FLOAT__: 'true',
  __CAPTURE_ENABLED__: 'true',
};

let replaced = 0;
for (const [k, v] of Object.entries(SUBS)) {
  const n = src.split(k).length - 1;
  src = src.split(k).join(v);
  replaced += n;
}
console.log('替换占位符:', replaced, '处');

let ok = true;

// ── 语法检查 ────────────────────────────────────────────────────
try {
  new Function(src);
  console.log('语法检查: 通过');
} catch (e) {
  ok = false;
  console.log('语法检查: 失败 ->', e.message.split('\n')[0]);
}

// ── 残留占位符（排除 JS 字面量） ────────────────────────────────
const LITERAL = new Set(['__WEBINJECT_MCP__', '__WEBINJECT_BRIDGE__', '__WEBINJECT__']);
const left = new Set();
for (const m of src.matchAll(/__[A-Z_]+__/g)) if (!LITERAL.has(m[0])) left.add(m[0]);
console.log(left.size ? `未替换占位符: ${[...left]}` : '无残留未替换占位符');
if (left.size) ok = false;

// ── 提取 window.__ewi 对象字面量的属性名 ────────────────────────
function extractObjectKeys(text, anchor) {
  const i = text.indexOf(anchor);
  if (i < 0) return null;
  const braceStart = text.indexOf('{', i);
  if (braceStart < 0) return null;

  const keys = new Set();
  let depth = 0;
  let i2 = braceStart;
  let lineStart = braceStart + 1;
  let atKeyPos = true;

  for (; i2 < text.length; i2++) {
    const c = text[i2];
    if (c === '{' || c === '(' || c === '[') depth++;
    else if (c === '}' || c === ')' || c === ']') {
      depth--;
      if (depth === 0) break;
    } else if (c === '\n') {
      atKeyPos = true;
      lineStart = i2 + 1;
    } else if (depth === 1 && atKeyPos && /[A-Za-z_$]/.test(c)) {
      // 深度 1、行首标识符，且后面紧跟冒号 → 是属性名
      const m = /^([A-Za-z_$][\w$]*)\s*:/.exec(text.slice(i2, i2 + 80));
      if (m) keys.add(m[1]);
      atKeyPos = false;
    } else if (depth === 1 && atKeyPos && /\s/.test(c)) {
      // 继续找行首第一个非空白字符
    } else {
      atKeyPos = false;
    }
  }
  return keys;
}

const exposed = extractObjectKeys(src, 'window.__ewi = {');
if (!exposed) {
  ok = false;
  console.log('❌ 找不到 window.__ewi 对象定义');
} else {
  console.log('\nJS 暴露的 __ewi 方法:', [...exposed].sort().join(', '));
}

// ── Java 侧调用的方法 ──────────────────────────────────────────
const javaPath = path.join(ROOT, 'app/src/main/java/dev/webinject/mcp/mcp/ToolHandlerImpl.kt');
const java = fs.existsSync(javaPath) ? fs.readFileSync(javaPath, 'utf8') : '';
const called = new Set();
for (const m of java.matchAll(/__ewi\.([A-Za-z_$][\w$]*)/g)) called.add(m[1]);

console.log('Java 调用的 __ewi 方法:', [...called].sort().join(', ') || '(无)');

if (exposed) {
  const missing = [...called].filter((c) => !exposed.has(c));
  if (missing.length) {
    ok = false;
    console.log('❌ Java 调用但 JS 未暴露:', missing.join(', '));
  } else {
    console.log('✓ Java 调用的方法全部由 JS 暴露');
  }
}

process.exit(ok ? 0 : 1);
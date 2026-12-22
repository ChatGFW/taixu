package top.wkbin.taixu.runtime.browser.js

import top.wkbin.taixu.core.browser.SelectorPolicy

/**
 * 只读页面脚本的侧信道与外带防护。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 * - [validateSelectorOrThrow]：Kotlin 侧复用 [SelectorPolicy.selectsByValue] 拦截按 `value` 属性探测与 `url(` 记号；
 * - [wrapReadOnlyScript]：先以词法括号平衡校验防 IIFE 逃逸，再用「兄弟闭包跳板」包裹（零 `eval`/`new Function`，兼容严格 CSP）：
 *   1. 屏蔽网络外带接口（`fetch`、`XMLHttpRequest`、`WebSocket`、`EventSource`、`open`、`navigator.sendBeacon`）；
 *   2. 封堵新建 `<iframe>` 及 `HTMLIFrameElement.prototype.contentWindow` / `contentDocument` 逃逸；
 *   3. 注入 `window.__taixuSafeValue(el)`，对密码框及 `cc-*` 自动填充输入脱敏返回 `"***"`；
 *   4. 临时包装 `Document.prototype` / `document` / `Element.prototype` 的 `querySelector(All)`，并在 `finally` 恢复原函数与 `RegExp.prototype.test`。
 */
object ReadOnlyJsGuard {
    /** 若 [selector] 试图按 `value` 属性匹配或包含 `url(`，抛出 [SecurityException]。 */
    fun validateSelectorOrThrow(selector: String) {
        if (SelectorPolicy.selectsByValue(selector)) {
            throw SecurityException(
                "Blocked CSS selector (value attribute or url() is disallowed in read-only scripts): $selector",
            )
        }
    }

    /**
     * 校验 [script] 的 `()` / `{}` / `[]` 词法平衡（跳过字符串、模板字面量、正则字面量、行注释与块注释），
     * 防止闭合兄弟函数字面量逃逸到外层守卫闭包。
     *
     * 仅在无歧义的表达式起始位置识别正则字面量；`return`/`throw` 等保留关键字在 `.` 之后、
     * `++`/`--` 之后、`)`/`}`/`]` 之后及上下文关键字（`of`/`await`）之后均保守视为除号 `/`（fail-closed）。
     */
    internal fun validateBalancedScriptOrThrow(script: String) {
        val stack = ArrayDeque<Char>()
        var i = 0
        val n = script.length
        var regexAllowed = true
        var afterDot = false

        fun isLineTerminator(ch: Char): Boolean = ch == '\n' || ch == '\r' || ch == '\u2028' || ch == '\u2029'

        fun skipTemplateTail() {
            while (i < n && script[i] != '`') {
                if (script[i] == '\\') i += 2
                else if (script[i] == '$' && i + 1 < n && script[i + 1] == '{') {
                    stack.addLast('`')
                    i += 2
                    afterDot = false
                    regexAllowed = true
                    return
                } else {
                    i++
                }
            }
            if (i >= n) throw SecurityException("Unclosed template literal in read-only script")
            i++
            afterDot = false
            regexAllowed = false
        }

        while (i < n) {
            val c = script[i]
            val next = if (i + 1 < n) script[i + 1] else '\u0000'
            when {
                c.isWhitespace() -> i++
                c == '/' && next == '/' -> { i += 2; while (i < n && script[i] != '\n') i++ }
                c == '/' && next == '*' -> {
                    val end = script.indexOf("*/", i + 2)
                    if (end < 0) throw SecurityException("Unclosed block comment in read-only script")
                    i = end + 2
                }
                c == '/' -> {
                    if (regexAllowed) {
                        i++
                        var inClass = false
                        var closed = false
                        while (i < n) {
                            val rc = script[i]
                            if (isLineTerminator(rc)) {
                                throw SecurityException("Unclosed regex literal in read-only script")
                            }
                            when {
                                rc == '\\' -> {
                                    if (i + 1 >= n || isLineTerminator(script[i + 1])) {
                                        throw SecurityException("Unclosed regex literal in read-only script")
                                    }
                                    i += 2
                                }
                                rc == '[' -> { inClass = true; i++ }
                                rc == ']' && inClass -> { inClass = false; i++ }
                                rc == '/' && !inClass -> {
                                    i++
                                    while (i < n && (script[i] in 'a'..'z' || script[i] in 'A'..'Z')) i++
                                    closed = true
                                    break
                                }
                                else -> i++
                            }
                        }
                        if (!closed) throw SecurityException("Unclosed regex literal in read-only script")
                        afterDot = false
                        regexAllowed = false
                    } else {
                        i += if (next == '=') 2 else 1
                        afterDot = false
                        regexAllowed = true
                    }
                }
                c == '\'' || c == '"' -> {
                    i++
                    while (i < n && script[i] != c) { if (script[i] == '\\') i += 2 else i++ }
                    if (i >= n) throw SecurityException("Unclosed string literal in read-only script")
                    i++
                    afterDot = false
                    regexAllowed = false
                }
                c == '`' -> { i++; skipTemplateTail() }
                c == '(' || c == '{' || c == '[' -> {
                    stack.addLast(c); i++; afterDot = false; regexAllowed = true
                }
                c == ')' || c == '}' || c == ']' -> {
                    val top = stack.removeLastOrNull() ?: throw SecurityException("Unbalanced '$c' in read-only script")
                    if (c == '}' && top == '`') {
                        i++; skipTemplateTail()
                    } else {
                        val expected = when (top) { '(' -> ')'; '{' -> '}'; '[' -> ']'; else -> '\u0000' }
                        if (c != expected) throw SecurityException("Mismatched delimiter '$c' in read-only script")
                        i++
                        afterDot = false
                        regexAllowed = false
                    }
                }
                c == '.' -> {
                    if (next in '0'..'9') {
                        i++
                        while (i < n && (script[i] == '_' || script[i] == '.' || script[i].isLetterOrDigit())) i++
                        afterDot = false
                        regexAllowed = false
                    } else {
                        i++
                        afterDot = true
                        regexAllowed = false
                    }
                }
                c in '0'..'9' -> {
                    i++
                    while (i < n && (script[i] == '_' || script[i] == '.' || script[i].isLetterOrDigit())) i++
                    afterDot = false
                    regexAllowed = false
                }
                c == '_' || c == '$' || c.isLetter() -> {
                    val start = i
                    i++
                    while (i < n && (script[i] == '_' || script[i] == '$' || script[i].isLetterOrDigit())) i++
                    val word = script.substring(start, i)
                    val wasAfterDot = afterDot
                    afterDot = false
                    regexAllowed = !wasAfterDot && word in REGEX_PREFIX_KEYWORDS
                }
                (c == '+' && next == '+') || (c == '-' && next == '-') -> {
                    i += 2; afterDot = false; regexAllowed = false
                }
                c in REGEX_PREFIX_PUNCTUATORS -> {
                    i++; afterDot = false; regexAllowed = true
                }
                else -> { i++; afterDot = false; regexAllowed = false }
            }
        }
        if (stack.isNotEmpty()) throw SecurityException("Unclosed delimiter in read-only script")
    }

    private const val REGEX_PREFIX_PUNCTUATORS = ",;:=?!&|^~+-*%<>"
    private val REGEX_PREFIX_KEYWORDS = setOf(
        "return", "throw", "case", "else", "do", "in",
        "instanceof", "typeof", "void", "delete", "new", "yield",
    )

    /** 以严格 CSP 兼容的兄弟闭包跳板包装 [userScript]（无 `eval`/`new Function`）。 */
    fun wrapReadOnlyScript(userScript: String): String {
        validateBalancedScriptOrThrow(userScript)
        return buildString {
            append("(function(__taixuRun){\n")
            append("  'use strict';\n")
            append("  const _call = Function.prototype.call;\n")
            append("  const _regTest = RegExp.prototype.test;\n")
            append("  const _defineProp = Object.defineProperty;\n")
            append("  const _getOwnDesc = Object.getOwnPropertyDescriptor;\n")
            append(SelectorPolicy.JS)
            append('\n')
            append(SAFE_VALUE_HELPER)
            append('\n')
            append("  const _blocked = () => { throw new Error('API is blocked in read-only script'); };\n")
            append("  const _checkSel = (sel) => {\n")
            append("    const s = String(sel);\n")
            append("    if (selectsByValue(s)) throw new Error('Blocked selector in read-only script: ' + s);\n")
            append("    return s;\n")
            append("  };\n")
            append("  const _g = (typeof globalThis !== 'undefined') ? globalThis : window;\n")
            append("  const _saved = [];\n")
            append("  const _patch = (obj, key, replacement) => {\n")
            append("    if (!obj) return;\n")
            append("    const desc = _getOwnDesc(obj, key);\n")
            append("    _saved.push([obj, key, desc]);\n")
            append("    try { _defineProp(obj, key, { value: replacement, writable: true, configurable: true, enumerable: desc ? desc.enumerable : false }); } catch (_) {\n")
            append("      try { obj[key] = replacement; } catch (__) {}\n")
            append("    }\n")
            append("  };\n")
            append("  const _patchGetter = (obj, key) => {\n")
            append("    if (!obj) return;\n")
            append("    const desc = _getOwnDesc(obj, key);\n")
            append("    _saved.push([obj, key, desc]);\n")
            append("    try { _defineProp(obj, key, { get: _blocked, configurable: true, enumerable: desc ? desc.enumerable : false }); } catch (_) {}\n")
            append("  };\n")
            append("  const _restore = () => {\n")
            append("    for (let i = _saved.length - 1; i >= 0; i--) {\n")
            append("      const [obj, key, desc] = _saved[i];\n")
            append("      try {\n")
            append("        if (desc) _defineProp(obj, key, desc);\n")
            append("        else delete obj[key];\n")
            append("      } catch (_) {}\n")
            append("    }\n")
            append("  };\n")
            append("  const _docProto = (typeof Document !== 'undefined' && Document.prototype) ? Document.prototype : null;\n")
            append("  const _elProto = (typeof Element !== 'undefined' && Element.prototype) ? Element.prototype : null;\n")
            append("  const _navProto = (typeof Navigator !== 'undefined' && Navigator.prototype) ? Navigator.prototype : null;\n")
            append("  const _iframeProto = (typeof HTMLIFrameElement !== 'undefined' && HTMLIFrameElement.prototype) ? HTMLIFrameElement.prototype : null;\n")
            append("  const _origDocQS = (_docProto && _docProto.querySelector) || document.querySelector;\n")
            append("  const _origDocQSA = (_docProto && _docProto.querySelectorAll) || document.querySelectorAll;\n")
            append("  const _origElQS = _elProto ? _elProto.querySelector : null;\n")
            append("  const _origElQSA = _elProto ? _elProto.querySelectorAll : null;\n")
            append("  const _origCreateEl = (_docProto && _docProto.createElement) || document.createElement;\n")
            append("  const _origCreateElNS = (_docProto && _docProto.createElementNS) || document.createElementNS;\n")
            append("  _patch(_g, 'fetch', _blocked);\n")
            append("  _patch(_g, 'XMLHttpRequest', _blocked);\n")
            append("  _patch(_g, 'WebSocket', _blocked);\n")
            append("  _patch(_g, 'EventSource', _blocked);\n")
            append("  _patch(_g, 'open', _blocked);\n")
            append("  if (_navProto) _patch(_navProto, 'sendBeacon', _blocked);\n")
            append("  if (typeof navigator !== 'undefined') _patch(navigator, 'sendBeacon', _blocked);\n")
            append("  if (_iframeProto) { _patchGetter(_iframeProto, 'contentWindow'); _patchGetter(_iframeProto, 'contentDocument'); }\n")
            append("  const _guardTag = (tag) => { if (String(tag || '').toLowerCase() === 'iframe') _blocked(); };\n")
            append("  if (_docProto) {\n")
            append("    _patch(_docProto, 'querySelector', function(sel) { return _call.call(_origDocQS, this, _checkSel(sel)); });\n")
            append("    _patch(_docProto, 'querySelectorAll', function(sel) { return _call.call(_origDocQSA, this, _checkSel(sel)); });\n")
            append("    _patch(_docProto, 'createElement', function(tag) { _guardTag(tag); return _call.call(_origCreateEl, this, tag); });\n")
            append("    _patch(_docProto, 'createElementNS', function(ns, tag) { _guardTag(tag); return _call.call(_origCreateElNS, this, ns, tag); });\n")
            append("  }\n")
            append("  _patch(document, 'querySelector', function(sel) { return _call.call(_origDocQS, this, _checkSel(sel)); });\n")
            append("  _patch(document, 'querySelectorAll', function(sel) { return _call.call(_origDocQSA, this, _checkSel(sel)); });\n")
            append("  _patch(document, 'createElement', function(tag) { _guardTag(tag); return _call.call(_origCreateEl, this, tag); });\n")
            append("  _patch(document, 'createElementNS', function(ns, tag) { _guardTag(tag); return _call.call(_origCreateElNS, this, ns, tag); });\n")
            append("  if (_elProto && _origElQS) _patch(_elProto, 'querySelector', function(sel) { return _call.call(_origElQS, this, _checkSel(sel)); });\n")
            append("  if (_elProto && _origElQSA) _patch(_elProto, 'querySelectorAll', function(sel) { return _call.call(_origElQSA, this, _checkSel(sel)); });\n")
            append("  _saved.push([RegExp.prototype, 'test', _getOwnDesc(RegExp.prototype, 'test')]);\n")
            append("  try {\n")
            append("    return __taixuRun();\n")
            append("  } finally {\n")
            append("    _restore();\n")
            append("  }\n")
            append("})(function(){\n")
            append("  'use strict';\n")
            append(userScript)
            append("\n});")
        }
    }

    /** `window.__taixuSafeValue(el)` 辅助函数：密码框与 `cc-*` 自动填充输入统一返回 `"***"`。 */
    internal const val SAFE_VALUE_HELPER: String = """
  const __taixuIsSensitiveInput = (el) => {
    if (!el) return false;
    const type = String(el.type || '').toLowerCase();
    if (type === 'password') return true;
    const ac = String(el.autocomplete || (el.getAttribute && el.getAttribute('autocomplete')) || '').toLowerCase();
    if (!ac) return false;
    return ac.split(/\s+/).some((tok) => tok.startsWith('cc-'));
  };
  const __taixuSafeValue = (el) => {
    if (!el) return '';
    if (__taixuIsSensitiveInput(el)) return '***';
    return el.value == null ? '' : String(el.value);
  };
  if (typeof window !== 'undefined') window.__taixuSafeValue = __taixuSafeValue;
"""
}

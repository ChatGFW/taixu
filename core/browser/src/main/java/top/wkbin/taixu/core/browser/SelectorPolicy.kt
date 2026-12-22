package top.wkbin.taixu.core.browser

/**
 * 交给页面的 CSS 选择器禁止按 `value` 属性匹配元素：
 * `input[value^="h"]` 这类选择器可逐字符侧信道探测密码框、隐藏字段的值。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 * 先按 CSS 选择器词法规则还原成浏览器实际解析的形态：去掉注释、解开转义（如 `v\61 lue`），
 * 去掉引号字符串内容（属性名不会出现在引号里）；支持命名空间（`*|value`、`|value`）。
 * 宁可多拦：转义出来的方括号也按 `value` 属性匹配处理；任何 `url(` 记号一律拦截。
 *
 * Kotlin 侧通过 [selectsByValue] 检查；页面内只读脚本通过 [JS] 共享同一套规则。
 */
object SelectorPolicy {
    /** 若 [selector] 可能按 `value` 属性匹配元素或包含 `url(`，返回 `true`。 */
    fun selectsByValue(selector: String): Boolean =
        plain(selector).let { URL_FUNCTION.containsMatchIn(it) || BY_VALUE.containsMatchIn(it) }

    /** `[`、可选命名空间、`value`，后面不再紧跟标识符字符。仅认 CSS 空白，与 [JS] 一致。 */
    private val BY_VALUE = Regex(
        """\[[ \t\n]*(?:[^ \t\n\[\]|]*[ \t\n]*\|[ \t\n]*)?value(?![\w\x{80}-\x{10FFFF}-])""",
        RegexOption.IGNORE_CASE,
    )

    /** 还原后出现 `url(`（名称可经转义拼出）：CSS 在此处开始 url 记号。 */
    private val URL_FUNCTION = Regex("""url\(""", RegexOption.IGNORE_CASE)

    /** 按 CSS 词法规则还原：换行统一为 `\n`；注释替换为空格；字符串字面量替换为 `""`；转义还原为字符。 */
    internal fun plain(selector: String): String {
        val s = selector.replace("\r\n", "\n").replace('\r', '\n').replace('\u000C', '\n')
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '/' && i + 1 < s.length && s[i + 1] == '*' -> {
                    val end = s.indexOf("*/", i + 2)
                    i = if (end < 0) s.length else end + 2
                    out.append(' ')
                }
                c == '"' || c == '\'' -> {
                    i++
                    while (i < s.length && s[i] != c && s[i] != '\n') {
                        i = when {
                            s[i] != '\\' -> i + 1
                            i + 1 < s.length && s[i + 1] == '\n' -> i + 2
                            else -> escape(s, i).second
                        }
                    }
                    if (i < s.length && s[i] == c) i++
                    out.append("\"\"")
                }
                c == '\\' && (i + 1 >= s.length || s[i + 1] != '\n') -> {
                    val (ch, next) = escape(s, i)
                    out.append(ch)
                    i = next
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    /** [i] 处为反斜杠：返回解出的字符及下一索引。1-6 位十六进制（可吞掉紧跟的一个 CSS 空白），否则取下一码点。 */
    private fun escape(s: String, i: Int): Pair<String, Int> {
        if (i + 1 >= s.length) return "\uFFFD" to s.length
        var j = i + 1
        while (j < s.length && j - i <= 6 && s[j].isHex()) j++
        if (j == i + 1) {
            val cp = s.codePointAt(j)
            return String(Character.toChars(cp)) to j + Character.charCount(cp)
        }
        val n = s.substring(i + 1, j).toInt(16)
        val ch = if (n == 0 || n in 0xD800..0xDFFF || n > 0x10FFFF) "\uFFFD" else String(Character.toChars(n))
        return ch to if (j < s.length && s[j] in " \t\n") j + 1 else j
    }

    private fun Char.isHex(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    /** 页面内 JS 版：定义 `selectsByValue(selector)`，与 Kotlin 实现逐行对应。 */
    val JS: String = """
  const selectsByValue = (() => {
    const _call = Function.prototype.call;
    const _test = RegExp.prototype.test;
    const _replace = String.prototype.replace;
    const _slice = String.prototype.slice;
    const _indexOf = String.prototype.indexOf;
    const _includes = String.prototype.includes;
    const HEX = /^[0-9a-fA-F]${'$'}/;
    const escape = (s, i) => {
      if (i + 1 >= s.length) return ['\ufffd', s.length];
      let j = i + 1;
      while (j < s.length && j - i <= 6 && _call.call(_test, HEX, s[j])) j++;
      if (j === i + 1) {
        const cp = s.codePointAt(j);
        return [String.fromCodePoint(cp), j + (cp > 0xffff ? 2 : 1)];
      }
      const n = parseInt(_call.call(_slice, s, i + 1, j), 16);
      const ch = n === 0 || (n >= 0xd800 && n <= 0xdfff) || n > 0x10ffff ? '\ufffd' : String.fromCodePoint(n);
      return [ch, j < s.length && _call.call(_includes, ' \t\n', s[j]) ? j + 1 : j];
    };
    const plain = (raw) => {
      const s = _call.call(_replace, String(raw), /\r\n?|\f/g, '\n');
      let out = '', i = 0;
      while (i < s.length) {
        const c = s[i];
        if (c === '/' && s[i + 1] === '*') {
          const end = _call.call(_indexOf, s, '*/', i + 2);
          i = end < 0 ? s.length : end + 2;
          out += ' ';
        } else if (c === '"' || c === "'") {
          i++;
          while (i < s.length && s[i] !== c && s[i] !== '\n') {
            i = s[i] !== '\\' ? i + 1 : s[i + 1] === '\n' ? i + 2 : escape(s, i)[1];
          }
          if (s[i] === c) i++;
          out += '""';
        } else if (c === '\\' && s[i + 1] !== '\n') {
          const [ch, next] = escape(s, i);
          out += ch;
          i = next;
        } else {
          out += c;
          i++;
        }
      }
      return out;
    };
    const BY_VALUE = /\[[ \t\n]*(?:[^ \t\n\[\]|]*[ \t\n]*\|[ \t\n]*)?value(?![\w\u0080-\uffff-])/i;
    const URL_FUNCTION = /url\(/i;
    return (s) => { const p = plain(s); return _call.call(_test, URL_FUNCTION, p) || _call.call(_test, BY_VALUE, p); };
  })();
""".trimIndent()
}

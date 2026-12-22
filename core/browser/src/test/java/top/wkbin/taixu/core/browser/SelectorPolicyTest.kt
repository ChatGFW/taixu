package top.wkbin.taixu.core.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectorPolicyTest {

    @Test
    fun `blocks direct and obfuscated value attribute selectors`() {
        assertTrue(SelectorPolicy.selectsByValue("input[value^=\"a\"]"))
        assertTrue(SelectorPolicy.selectsByValue("input[ VALUE = 'secret' ]"))
        assertTrue(SelectorPolicy.selectsByValue("input[v\\61 lue='x']"))
        assertTrue(SelectorPolicy.selectsByValue("input[/*c*/value='x']"))
        assertTrue(SelectorPolicy.selectsByValue("input[*|value='x']"))
        assertTrue(SelectorPolicy.selectsByValue("input[|value='x']"))
        assertTrue(SelectorPolicy.selectsByValue("input[ns|value='x']"))
        assertTrue(SelectorPolicy.selectsByValue("input.\\5b value"))
        assertTrue(SelectorPolicy.selectsByValue("input[value]"))
    }

    @Test
    fun `blocks url function token including escaped spelling`() {
        assertTrue(SelectorPolicy.selectsByValue("div { background: url(http://x) }"))
        assertTrue(SelectorPolicy.selectsByValue("\\75 rl(foo)"))
        assertTrue(SelectorPolicy.selectsByValue("a[href='x']:has(u\\72 l(y))"))
    }

    @Test
    fun `allows safe selectors and value inside quotes or longer attribute names`() {
        assertFalse(SelectorPolicy.selectsByValue("input[type='password']"))
        assertFalse(SelectorPolicy.selectsByValue("input[name=\"username\"]"))
        assertFalse(SelectorPolicy.selectsByValue("input[placeholder='[value]']"))
        assertFalse(SelectorPolicy.selectsByValue("input[data-value='ok']"))
        assertFalse(SelectorPolicy.selectsByValue("input[value-label='ok']"))
        assertFalse(SelectorPolicy.selectsByValue(".value > span#value"))
        assertFalse(SelectorPolicy.selectsByValue("button[aria-label='submit /* [value] */']"))
    }

    @Test
    fun `js policy defines selectsByValue matching core regexes`() {
        val js = SelectorPolicy.JS
        assertTrue(js.contains("const selectsByValue ="))
        assertTrue(js.contains("const BY_VALUE ="))
        assertTrue(js.contains("const URL_FUNCTION ="))
        assertTrue(js.contains("plain(s)"))
    }
}

package com.borovas.animadroid.provider.miruro

/**
 * Minimal reader for the JavaScript object literals SvelteKit (devalue) inlines into Miruro pages:
 * `{id:"x",n:1,list:[a,b],v:void 0}` with unquoted keys, and hoisted variables that are filled by statements
 * like `a.id="1";` or `d[0]={...};` inside `(function(a,b){...; return VALUE}(args))`.
 *
 * Values become Kotlin types: [Map] (insertion-ordered, mutable), [MutableList], [String], [Double], [Boolean] or null.
 * Unknown identifiers and constructs it cannot read (`new Date(..)`, calls) become null instead of failing, so one odd
 * field never hides the rest of the page.
 */
internal class JsLiteral private constructor(private val src: String, private var pos: Int, private val env: MutableMap<String, Any?>) {

    companion object {
        /** Parses the value starting at [start] (after optional whitespace); identifiers are looked up in [env]. */
        fun parseAt(src: String, start: Int, env: MutableMap<String, Any?> = HashMap()): Any? =
            runCatching { JsLiteral(src, start, env).value() }.getOrNull()

        /**
         * Evaluates every `__sveltekit_xxx.resolve(n, () => EXPR)` chunk of a page and returns the results in page order.
         * EXPR is either a literal or an IIFE `(function(a,b){statements; return VALUE}(args))`.
         */
        fun svelteKitChunks(html: String): List<Any?> =
            Regex("""__sveltekit_\w+\.resolve\(\d+,\s*\(\)\s*=>\s*""").findAll(html).mapNotNull { m ->
                runCatching { JsLiteral(html, m.range.last + 1, HashMap()).chunk() }.getOrNull()
            }.toList()

        /** Depth-first search for the first map holding [key] (e.g. "tracks", "episodes", "items"). */
        fun findKey(root: Any?, key: String): Any? {
            val seen = java.util.IdentityHashMap<Any, Unit>()
            fun walk(v: Any?): Any? {
                if (v == null || v is String || v is Double || v is Boolean) return null
                if (seen.put(v, Unit) != null) return null
                when (v) {
                    is Map<*, *> -> {
                        if (v.containsKey(key)) return v[key]
                        for (child in v.values) walk(child)?.let { return it }
                    }
                    is List<*> -> for (child in v) walk(child)?.let { return it }
                }
                return null
            }
            return walk(root)
        }
    }

    private fun chunk(): Any? {
        ws()
        // `(function(a,b){...}(x,y))` - possibly with the outer paren.
        val save = pos
        if (peek() == '(') {
            pos++
            ws()
            if (src.startsWith("function", pos)) return iife()
            pos = save
        }
        if (src.startsWith("function", pos)) return iife()
        return value()
    }

    private fun iife(): Any? {
        pos += "function".length
        ws(); expect('(')
        val params = ArrayList<String>()
        while (true) {
            ws()
            if (peek() == ')') { pos++; break }
            params += ident()
            ws()
            if (peek() == ',') pos++
        }
        ws(); expect('{')
        val bodyStart = pos
        val bodyEnd = matchingBrace(bodyStart - 1)
        // Arguments follow the body: `}(args)`.
        pos = bodyEnd + 1
        ws()
        val args = ArrayList<Any?>()
        if (peek() == '(') {
            pos++
            while (true) {
                ws()
                if (peek() == ')') { pos++; break }
                args += value()
                ws()
                if (peek() == ',') pos++
            }
        }
        params.forEachIndexed { i, p -> env[p] = args.getOrNull(i) }
        // Run the body statements.
        pos = bodyStart
        while (true) {
            ws()
            if (pos >= bodyEnd) return null
            if (src.startsWith("return", pos) && !isIdentChar(src.getOrNull(pos + 6))) {
                pos += 6
                return value()
            }
            statement()
            ws()
            if (peek() == ';') pos++
        }
    }

    /** `name.key=VALUE`, `name[3]=VALUE`, `name=VALUE`. */
    private fun statement() {
        val name = ident()
        ws()
        when (peek()) {
            '.' -> {
                pos++
                val key = ident()
                ws(); expect('=')
                val v = value()
                @Suppress("UNCHECKED_CAST")
                (env[name] as? MutableMap<String, Any?>)?.put(key, v)
            }
            '[' -> {
                pos++
                ws()
                val idx = number().toInt()
                ws(); expect(']'); ws(); expect('=')
                val v = value()
                @Suppress("UNCHECKED_CAST")
                val list = env[name] as? MutableList<Any?>
                if (list != null) {
                    while (list.size <= idx) list += null
                    list[idx] = v
                }
            }
            '=' -> { pos++; env[name] = value() }
            else -> error("unexpected statement at $pos")
        }
    }

    private fun value(): Any? {
        ws()
        val c = peek() ?: error("eof")
        return when {
            c == '{' -> obj()
            c == '[' -> arr()
            c == '"' || c == '\'' || c == '`' -> string()
            c == '-' || c == '.' || c.isDigit() -> number()
            isIdentStart(c) -> identValue()
            else -> error("unexpected '$c' at $pos")
        }
    }

    private fun obj(): MutableMap<String, Any?> {
        expect('{')
        val map = LinkedHashMap<String, Any?>()
        while (true) {
            ws()
            if (peek() == '}') { pos++; return map }
            val key = when (peek()) {
                '"', '\'' -> string()
                else -> if (peek()?.isDigit() == true) number().let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } else ident()
            }
            ws(); expect(':')
            map[key] = value()
            ws()
            if (peek() == ',') pos++
        }
    }

    private fun arr(): MutableList<Any?> {
        expect('[')
        val list = ArrayList<Any?>()
        while (true) {
            ws()
            if (peek() == ']') { pos++; return list }
            if (peek() == ',') { list += null; pos++; continue } // hole
            list += value()
            ws()
            if (peek() == ',') pos++
        }
    }

    private fun identValue(): Any? {
        val name = ident()
        return when (name) {
            "true" -> true
            "false" -> false
            "null", "undefined" -> null
            "NaN" -> Double.NaN
            "Infinity" -> Double.POSITIVE_INFINITY
            "void" -> { ws(); value(); null }
            "new" -> { ws(); ident(); skipCallArgs(); null }
            "Array" -> {
                ws()
                if (peek() == '(') { pos++; ws(); val n = if (peek() == ')') 0 else number().toInt(); ws(); expect(')'); MutableList<Any?>(n) { null } }
                else null
            }
            else -> {
                ws()
                if (peek() == '(') { skipCallArgs(); null } else env[name]
            }
        }
    }

    private fun skipCallArgs() {
        ws()
        if (peek() != '(') return
        var depth = 0
        while (pos < src.length) {
            when (src[pos]) {
                '(' -> depth++
                ')' -> { depth--; if (depth == 0) { pos++; return } }
                '"', '\'', '`' -> { string(); continue }
            }
            pos++
        }
    }

    private fun string(): String {
        val q = src[pos++]
        val sb = StringBuilder()
        while (true) {
            val c = src[pos++]
            when {
                c == q -> return sb.toString()
                c == '\\' -> {
                    val e = src[pos++]
                    when (e) {
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000c'); 'v' -> sb.append('\u000b'); '0' -> sb.append('\u0000')
                        'u' -> if (src[pos] == '{') {
                            val end = src.indexOf('}', pos)
                            sb.appendCodePoint(src.substring(pos + 1, end).toInt(16)); pos = end + 1
                        } else { sb.append(src.substring(pos, pos + 4).toInt(16).toChar()); pos += 4 }
                        'x' -> { sb.append(src.substring(pos, pos + 2).toInt(16).toChar()); pos += 2 }
                        '\n' -> Unit
                        else -> sb.append(e)
                    }
                }
                else -> sb.append(c)
            }
        }
    }

    private fun number(): Double {
        val start = pos
        if (peek() == '-' || peek() == '+') pos++
        while (pos < src.length && (src[pos].isDigit() || src[pos] in ".eE" ||
                ((src[pos] == '-' || src[pos] == '+') && src[pos - 1] in "eE"))) pos++
        return src.substring(start, pos).toDouble()
    }

    private fun ident(): String {
        ws()
        val start = pos
        if (!isIdentStart(peek())) error("identifier expected at $pos")
        while (isIdentChar(src.getOrNull(pos))) pos++
        return src.substring(start, pos)
    }

    /** Index of the '}' matching the '{' at [open], skipping strings. */
    private fun matchingBrace(open: Int): Int {
        var depth = 0
        var i = open
        while (i < src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return i }
                '"', '\'', '`' -> {
                    val q = src[i]; i++
                    while (i < src.length && src[i] != q) { if (src[i] == '\\') i++; i++ }
                }
            }
            i++
        }
        error("unbalanced braces")
    }

    private fun peek(): Char? = src.getOrNull(pos)
    private fun ws() { while (pos < src.length && src[pos].isWhitespace()) pos++ }
    private fun expect(c: Char) { if (peek() != c) error("'$c' expected at $pos, got '${peek()}'"); pos++ }
    private fun isIdentStart(c: Char?) = c != null && (c.isLetter() || c == '_' || c == '$')
    private fun isIdentChar(c: Char?) = c != null && (c.isLetterOrDigit() || c == '_' || c == '$')
}

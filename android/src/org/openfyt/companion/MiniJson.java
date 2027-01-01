package org.openfyt.companion;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal bounded pure-JVM JSON reader shared by DecoderCapture and release metadata. */
final class MiniJson {
    private static final int MAX_DEPTH = 2;

    static final class ParseException extends RuntimeException {
        ParseException(String message) { super(message); }
    }

    private MiniJson() {}

    static Object parse(String text) {
        return parse(text, MAX_DEPTH);
    }

    static Object parse(String text, int maxDepth) {
        if (text == null) throw new ParseException("null input");
        if (maxDepth < 1 || maxDepth > 128) throw new ParseException("Invalid depth limit");
        Parser parser = new Parser(text, maxDepth);
        parser.skipWhitespace();
        Object value = parser.value(0);
        parser.skipWhitespace();
        if (parser.pos != text.length()) throw new ParseException("Trailing data");
        return value;
    }

    private static final class Parser {
        final String text;
        final int length;
        final int maxDepth;
        int pos;

        Parser(String text, int maxDepth) {
            this.text = text;
            this.length = text.length();
            this.maxDepth = maxDepth;
        }

        void skipWhitespace() {
            while (pos < length) {
                char c = text.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }

        Object value(int depth) {
            skipWhitespace();
            if (pos >= length) throw new ParseException("Unexpected end");
            char c = text.charAt(pos);
            if (c == '{') {
                if (depth >= maxDepth) throw new ParseException("Nesting too deep");
                return object(depth + 1);
            }
            if (c == '[') {
                if (depth >= maxDepth) throw new ParseException("Nesting too deep");
                return array(depth + 1);
            }
            if (c == '"') return string();
            if (c == 't') { literal("true"); return Boolean.TRUE; }
            if (c == 'f') { literal("false"); return Boolean.FALSE; }
            if (c == 'n') { literal("null"); return null; }
            if (c == '-' || (c >= '0' && c <= '9')) return number();
            throw new ParseException("Unexpected character");
        }

        Map<String, Object> object(int depth) {
            pos++;
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (pos < length && text.charAt(pos) == '}') { pos++; return map; }
            while (true) {
                skipWhitespace();
                if (pos >= length || text.charAt(pos) != '"') throw new ParseException("Expected key");
                String key = string();
                skipWhitespace();
                if (pos >= length || text.charAt(pos) != ':') throw new ParseException("Expected colon");
                pos++;
                map.put(key, value(depth));
                skipWhitespace();
                if (pos >= length) throw new ParseException("Unterminated object");
                char c = text.charAt(pos++);
                if (c == '}') return map;
                if (c != ',') throw new ParseException("Expected comma");
            }
        }

        List<Object> array(int depth) {
            pos++;
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (pos < length && text.charAt(pos) == ']') { pos++; return list; }
            while (true) {
                list.add(value(depth));
                skipWhitespace();
                if (pos >= length) throw new ParseException("Unterminated array");
                char c = text.charAt(pos++);
                if (c == ']') return list;
                if (c != ',') throw new ParseException("Expected comma");
            }
        }

        String string() {
            pos++;
            StringBuilder out = new StringBuilder();
            while (pos < length) {
                char c = text.charAt(pos++);
                if (c == '"') return out.toString();
                if (c == '\\') {
                    if (pos >= length) throw new ParseException("Unterminated escape");
                    char e = text.charAt(pos++);
                    switch (e) {
                        case '"': out.append('"'); break;
                        case '\\': out.append('\\'); break;
                        case '/': out.append('/'); break;
                        case 'b': out.append('\b'); break;
                        case 'f': out.append('\f'); break;
                        case 'n': out.append('\n'); break;
                        case 'r': out.append('\r'); break;
                        case 't': out.append('\t'); break;
                        case 'u':
                            if (pos + 4 > length) throw new ParseException("Bad unicode escape");
                            int code = 0;
                            for (int i = 0; i < 4; i++) {
                                int digit = Character.digit(text.charAt(pos++), 16);
                                if (digit < 0) throw new ParseException("Bad unicode escape");
                                code = (code << 4) | digit;
                            }
                            out.append((char) code);
                            break;
                        default: throw new ParseException("Bad escape");
                    }
                } else {
                    if (c < 0x20) throw new ParseException("Control character");
                    out.append(c);
                }
            }
            throw new ParseException("Unterminated string");
        }

        Object number() {
            int start = pos;
            if (text.charAt(pos) == '-') {
                pos++;
                if (pos >= length) throw new ParseException("Bad number");
            }
            char c = text.charAt(pos);
            if (c == '0') {
                pos++;
                if (pos < length && isDigit(text.charAt(pos))) throw new ParseException("Leading zero");
            } else if (c >= '1' && c <= '9') {
                pos++;
                while (pos < length && isDigit(text.charAt(pos))) pos++;
            } else {
                throw new ParseException("Bad number");
            }
            boolean floating = false;
            if (pos < length && text.charAt(pos) == '.') {
                floating = true;
                pos++;
                if (pos >= length || !isDigit(text.charAt(pos))) throw new ParseException("Bad fraction");
                while (pos < length && isDigit(text.charAt(pos))) pos++;
            }
            if (pos < length && (text.charAt(pos) == 'e' || text.charAt(pos) == 'E')) {
                floating = true;
                pos++;
                if (pos < length && (text.charAt(pos) == '+' || text.charAt(pos) == '-')) pos++;
                if (pos >= length || !isDigit(text.charAt(pos))) throw new ParseException("Bad exponent");
                while (pos < length && isDigit(text.charAt(pos))) pos++;
            }
            String token = text.substring(start, pos);
            if (floating) {
                double value = Double.parseDouble(token);
                if (Double.isNaN(value) || Double.isInfinite(value)) throw new ParseException("Number out of range");
                return value;
            }
            try {
                return Long.parseLong(token);
            } catch (NumberFormatException e) {
                throw new ParseException("Integer out of range");
            }
        }

        void literal(String word) {
            if (!text.startsWith(word, pos)) throw new ParseException("Bad literal");
            pos += word.length();
        }

        static boolean isDigit(char c) { return c >= '0' && c <= '9'; }
    }
}

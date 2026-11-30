package com.kavach;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.*;

/** Small JSON reader/writer so the project needs no external libraries. */
public final class Json {
    private Json() {}

    public static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out);
        return out.toString();
    }

    private static void write(Object v, StringBuilder out) {
        if (v == null) out.append("null");
        else if (v instanceof String s) quote(s, out);
        else if (v instanceof Boolean) out.append(v);
        else if (v instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isFinite(d)) out.append("null");
            else if (d == Math.rint(d) && Math.abs(d) < 1e15) out.append((long) d);
            else out.append(d);
        } else if (v instanceof Map<?, ?> map) {
            out.append('{');
            String sep = "";
            for (var e : map.entrySet()) {
                out.append(sep);
                quote(String.valueOf(e.getKey()), out);
                out.append(':');
                write(e.getValue(), out);
                sep = ",";
            }
            out.append('}');
        } else if (v instanceof Collection<?> list) {
            out.append('[');
            String sep = "";
            for (Object item : list) {
                out.append(sep);
                write(item, out);
                sep = ",";
            }
            out.append(']');
        } else if (v.getClass().isRecord()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (RecordComponent c : v.getClass().getRecordComponents()) {
                try {
                    map.put(c.getName(), c.getAccessor().invoke(v));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
            write(map, out);
        } else throw new IllegalArgumentException("Cannot serialise " + v.getClass());
    }

    private static void quote(String s, StringBuilder out) {
        out.append('"');
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        out.append('"');
    }

    /** Parses JSON into Map, List, String, Double, Boolean or null. */
    public static Object parse(String text) {
        Parser p = new Parser(text);
        Object value = p.value(0);
        p.skipSpace();
        if (p.pos != text.length()) throw new IllegalArgumentException("Invalid JSON");
        return value;
    }

    /** Converts parsed JSON back into a record (or list of records). */
    @SuppressWarnings("unchecked")
    public static <T> T convert(Object v, Type type) {
        if (v == null) return null;
        if (type == int.class || type == Integer.class) return (T) Integer.valueOf(((Number) v).intValue());
        if (type == long.class || type == Long.class) return (T) Long.valueOf(((Number) v).longValue());
        if (type == double.class || type == Double.class) return (T) Double.valueOf(((Number) v).doubleValue());
        if (type instanceof ParameterizedType pt) {
            List<Object> out = new ArrayList<>();
            for (Object item : (List<?>) v) out.add(convert(item, pt.getActualTypeArguments()[0]));
            return (T) out;
        }
        if (type instanceof Class<?> cls && cls.isRecord()) {
            Map<?, ?> map = (Map<?, ?>) v;
            RecordComponent[] parts = cls.getRecordComponents();
            Class<?>[] types = new Class<?>[parts.length];
            Object[] args = new Object[parts.length];
            for (int i = 0; i < parts.length; i++) {
                types[i] = parts[i].getType();
                args[i] = convert(map.get(parts[i].getName()), parts[i].getGenericType());
            }
            try {
                return (T) cls.getDeclaredConstructor(types).newInstance(args);
            } catch (ReflectiveOperationException e) {
                throw new IllegalArgumentException("Bad data for " + cls.getSimpleName(), e);
            }
        }
        return (T) v;
    }

    private static final class Parser {
        private final String s;
        private int pos;

        Parser(String s) { this.s = s; }

        void skipSpace() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
        }

        private char peek() {
            skipSpace();
            if (pos >= s.length()) throw new IllegalArgumentException("Invalid JSON");
            return s.charAt(pos);
        }

        private void expect(char c) {
            if (peek() != c) throw new IllegalArgumentException("Invalid JSON");
            pos++;
        }

        Object value(int depth) {
            if (depth > 30) throw new IllegalArgumentException("JSON too deeply nested");
            char c = peek();
            if (c == '{') {
                pos++;
                Map<String, Object> map = new LinkedHashMap<>();
                if (peek() == '}') { pos++; return map; }
                while (true) {
                    if (peek() != '"') throw new IllegalArgumentException("Invalid JSON");
                    String key = string();
                    expect(':');
                    map.put(key, value(depth + 1));
                    if (peek() == ',') { pos++; continue; }
                    expect('}');
                    return map;
                }
            }
            if (c == '[') {
                pos++;
                List<Object> list = new ArrayList<>();
                if (peek() == ']') { pos++; return list; }
                while (true) {
                    list.add(value(depth + 1));
                    if (peek() == ',') { pos++; continue; }
                    expect(']');
                    return list;
                }
            }
            if (c == '"') return string();
            if (s.startsWith("true", pos)) { pos += 4; return true; }
            if (s.startsWith("false", pos)) { pos += 5; return false; }
            if (s.startsWith("null", pos)) { pos += 4; return null; }
            int start = pos;
            while (pos < s.length() && "+-.eE0123456789".indexOf(s.charAt(pos)) >= 0) pos++;
            return Double.valueOf(s.substring(start, pos));
        }

        private String string() {
            pos++;
            StringBuilder out = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return out.toString();
                if (c != '\\') { out.append(c); continue; }
                if (pos >= s.length()) break;
                char e = s.charAt(pos++);
                switch (e) {
                    case 'n' -> out.append('\n');
                    case 't' -> out.append('\t');
                    case 'r' -> out.append('\r');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'u' -> {
                        if (pos + 4 > s.length()) throw new IllegalArgumentException("Invalid JSON");
                        out.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                        pos += 4;
                    }
                    default -> out.append(e);
                }
            }
            throw new IllegalArgumentException("Invalid JSON");
        }
    }
}

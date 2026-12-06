package nativecore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small JSON codec for the local engine protocol. No script engine or external runtime is needed. */
public final class Json {
    private final String source;
    private int index;

    private Json(String source) { this.source = source; }

    public static Object parse(String source) {
        Json reader = new Json(source);
        Object value = reader.value();
        reader.space();
        if (reader.index != source.length()) throw new IllegalArgumentException("Trailing JSON data");
        return value;
    }

    public static String stringify(Object value) {
        if (value == null) return "null";
        if (value instanceof String text) {
            StringBuilder out = new StringBuilder("\"");
            for (char ch : text.toCharArray()) {
                switch (ch) {
                    case '"' -> out.append("\\\"");
                    case '\\' -> out.append("\\\\");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    default -> {
                        if (ch < 32) out.append(String.format("\\u%04x", (int) ch));
                        else out.append(ch);
                    }
                }
            }
            return out.append('"').toString();
        }
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        if (value instanceof Map<?, ?> map) {
            List<String> entries = new ArrayList<>();
            map.forEach((key, item) -> entries.add(stringify(String.valueOf(key)) + ":" + stringify(item)));
            return "{" + String.join(",", entries) + "}";
        }
        if (value instanceof Iterable<?> items) {
            List<String> entries = new ArrayList<>();
            items.forEach(item -> entries.add(stringify(item)));
            return "[" + String.join(",", entries) + "]";
        }
        throw new IllegalArgumentException("Unsupported JSON value: " + value.getClass());
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> object(Object value) {
        return value instanceof Map<?, ?> ? (Map<String, Object>) value : Map.of();
    }

    public static List<?> array(Object value) { return value instanceof List<?> list ? list : List.of(); }
    public static String string(Object value) { return value == null ? "" : String.valueOf(value); }
    public static boolean bool(Object value) { return Boolean.TRUE.equals(value); }

    private void space() { while (index < source.length() && Character.isWhitespace(source.charAt(index))) index++; }
    private char peek() { return index < source.length() ? source.charAt(index) : '\0'; }
    private char next() { if (index == source.length()) throw new IllegalArgumentException("Incomplete JSON"); return source.charAt(index++); }

    private Object value() {
        space();
        return switch (peek()) {
            case '{' -> object();
            case '[' -> array();
            case '"' -> quoted();
            case 't' -> literal("true", true);
            case 'f' -> literal("false", false);
            case 'n' -> literal("null", null);
            default -> number();
        };
    }

    private Object literal(String token, Object value) {
        if (!source.startsWith(token, index)) throw new IllegalArgumentException("Invalid JSON literal");
        index += token.length();
        return value;
    }

    private Map<String, Object> object() {
        next();
        Map<String, Object> result = new LinkedHashMap<>();
        space();
        if (peek() == '}') { next(); return result; }
        while (true) {
            space();
            String key = quoted();
            space();
            if (next() != ':') throw new IllegalArgumentException("Expected colon");
            result.put(key, value());
            space();
            char separator = next();
            if (separator == '}') return result;
            if (separator != ',') throw new IllegalArgumentException("Expected comma");
        }
    }

    private List<Object> array() {
        next();
        List<Object> result = new ArrayList<>();
        space();
        if (peek() == ']') { next(); return result; }
        while (true) {
            result.add(value());
            space();
            char separator = next();
            if (separator == ']') return result;
            if (separator != ',') throw new IllegalArgumentException("Expected comma");
        }
    }

    private String quoted() {
        if (next() != '"') throw new IllegalArgumentException("Expected string");
        StringBuilder out = new StringBuilder();
        while (true) {
            char ch = next();
            if (ch == '"') return out.toString();
            if (ch != '\\') { out.append(ch); continue; }
            char escape = next();
            switch (escape) {
                case '"', '\\', '/' -> out.append(escape);
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    if (index + 4 > source.length()) throw new IllegalArgumentException("Invalid Unicode escape");
                    out.append((char) Integer.parseInt(source.substring(index, index + 4), 16));
                    index += 4;
                }
                default -> throw new IllegalArgumentException("Invalid string escape");
            }
        }
    }

    private Number number() {
        int start = index;
        if (peek() == '-') index++;
        while (Character.isDigit(peek())) index++;
        if (peek() == '.') { index++; while (Character.isDigit(peek())) index++; }
        if (peek() == 'e' || peek() == 'E') {
            index++;
            if (peek() == '+' || peek() == '-') index++;
            while (Character.isDigit(peek())) index++;
        }
        if (start == index) throw new IllegalArgumentException("Invalid JSON number");
        String token = source.substring(start, index);
        return token.contains(".") || token.contains("e") || token.contains("E")
            ? Double.parseDouble(token) : Long.parseLong(token);
    }
}

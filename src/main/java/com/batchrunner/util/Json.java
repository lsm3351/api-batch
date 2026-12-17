package com.batchrunner.util;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 외부 라이브러리 없이 동작하는 최소 JSON 파서/직렬화기.
 * (폐쇄망 반입 부담을 줄이기 위해 Jackson/Gson 대신 직접 구현)
 *
 * <ul>
 *   <li>읽기: 객체 → LinkedHashMap(키 순서 유지), 배열 → ArrayList, 정수 → Long, 실수 → Double,
 *       문자열/불리언/null 은 그대로</li>
 *   <li>쓰기: 위 타입을 2칸 들여쓰기 JSON 으로 출력 (설정 파일을 사람이 열어봐도 읽기 쉽게)</li>
 *   <li>오류 메시지에 행/열 위치를 포함 (본문 JSON 검사 버튼에서 사용)</li>
 * </ul>
 * 재귀 하강(recursive descent) 방식: 현재 위치(pos)의 첫 글자를 보고 값의 종류를 판단해 읽는다.
 */
public final class Json {

    private final String s;
    private int pos;

    private Json(String s) {
        this.s = s;
    }

    /**
     * JSON 문자열 → 자바 객체. UTF-8 BOM 은 무시한다 (메모장에서 저장한 파일 대응).
     *
     * @throws IllegalArgumentException 문법 오류 (행/열 포함)
     */
    public static Object parse(String text) {
        if (text == null) throw new IllegalArgumentException("JSON 문자열이 없습니다.");
        if (!text.isEmpty() && text.charAt(0) == '﻿') text = text.substring(1);
        Json p = new Json(text);
        p.skipWs();
        Object v = p.readValue();
        p.skipWs();
        if (p.pos < p.s.length()) throw p.error("JSON 뒤에 불필요한 문자가 있습니다");
        return v;
    }

    /** 문법 검사용. 오류가 없으면 null, 있으면 메시지. */
    public static String validate(String text) {
        try {
            parse(text);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private IllegalArgumentException error(String msg) {
        int line = 1, col = 1;
        for (int i = 0; i < pos && i < s.length(); i++) {
            if (s.charAt(i) == '\n') { line++; col = 1; } else col++;
        }
        return new IllegalArgumentException(msg + " (" + line + "행 " + col + "열)");
    }

    private void skipWs() {
        while (pos < s.length()) {
            char c = s.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
            else break;
        }
    }

    /** 현재 위치의 값 하나를 읽는다: 첫 글자로 종류 판단 */
    private Object readValue() {
        if (pos >= s.length()) throw error("값이 필요합니다");
        char c = s.charAt(pos);
        switch (c) {
            case '{': return readObject();
            case '[': return readArray();
            case '"': return readString();
            case 't': expect("true"); return Boolean.TRUE;
            case 'f': expect("false"); return Boolean.FALSE;
            case 'n': expect("null"); return null;
            default:
                if (c == '-' || (c >= '0' && c <= '9')) return readNumber();
                throw error("예상하지 못한 문자 '" + c + "'");
        }
    }

    private void expect(String word) {
        if (!s.startsWith(word, pos)) throw error("'" + word + "' 이(가) 필요합니다");
        pos += word.length();
    }

    private Map<String, Object> readObject() {
        Map<String, Object> map = new LinkedHashMap<>();
        pos++; // {
        skipWs();
        if (peek() == '}') { pos++; return map; }
        while (true) {
            skipWs();
            if (peek() != '"') throw error("객체 키(문자열)가 필요합니다");
            String key = readString();
            skipWs();
            if (peek() != ':') throw error("':' 이(가) 필요합니다");
            pos++;
            skipWs();
            map.put(key, readValue());
            skipWs();
            char c = peek();
            if (c == ',') { pos++; continue; }
            if (c == '}') { pos++; return map; }
            throw error("',' 또는 '}' 이(가) 필요합니다");
        }
    }

    private List<Object> readArray() {
        List<Object> list = new ArrayList<>();
        pos++; // [
        skipWs();
        if (peek() == ']') { pos++; return list; }
        while (true) {
            skipWs();
            list.add(readValue());
            skipWs();
            char c = peek();
            if (c == ',') { pos++; continue; }
            if (c == ']') { pos++; return list; }
            throw error("',' 또는 ']' 이(가) 필요합니다");
        }
    }

    private char peek() {
        return pos < s.length() ? s.charAt(pos) : '\0';
    }

    private String readString() {
        pos++; // "
        StringBuilder sb = new StringBuilder();
        while (true) {
            if (pos >= s.length()) throw error("문자열이 닫히지 않았습니다");
            char c = s.charAt(pos++);
            if (c == '"') return sb.toString();
            if (c == '\\') {
                if (pos >= s.length()) throw error("잘못된 이스케이프");
                char e = s.charAt(pos++);
                switch (e) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (pos + 4 > s.length()) throw error("잘못된 유니코드 이스케이프");
                        sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                        pos += 4;
                        break;
                    default: throw error("잘못된 이스케이프 '\\" + e + "'");
                }
            } else {
                sb.append(c);
            }
        }
    }

    private Object readNumber() {
        int start = pos;
        if (peek() == '-') pos++;
        while (pos < s.length() && "0123456789+-.eE".indexOf(s.charAt(pos)) >= 0) pos++;
        String num = s.substring(start, pos);
        try {
            if (num.contains(".") || num.contains("e") || num.contains("E")) return Double.parseDouble(num);
            return Long.parseLong(num);
        } catch (NumberFormatException ex) {
            throw error("잘못된 숫자 '" + num + "'");
        }
    }

    // ------------------------------------------------------------------ write

    /** 자바 객체(Map/List/String/Number/Boolean/null) → 들여쓰기된 JSON 문자열 */
    public static String write(Object value) {
        StringBuilder sb = new StringBuilder();
        write(sb, value, 0);
        return sb.toString();
    }

    /** JSON 텍스트를 들여쓰기 정렬한다. */
    public static String pretty(String text) {
        return write(parse(text));
    }

    /**
     * 따옴표 없이 그대로 출력할 조각. 본문 그리드를 JSON 텍스트로 바꿀 때 숫자 자리의 {{변수}} 를
     * "count": {{n}} 처럼 원문 그대로 두기 위해 쓴다.
     */
    public static final class Raw {
        public final String text;
        public Raw(String text) { this.text = text; }
        @Override public String toString() { return text; }
    }

    /** 한 줄짜리 JSON (그리드 셀에 객체/배열 값을 표시할 때 사용) */
    public static String writeCompact(Object value) {
        StringBuilder sb = new StringBuilder();
        writeCompact(sb, value);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void writeCompact(StringBuilder sb, Object v) {
        if (v instanceof Map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) {
                if (!first) sb.append(", ");
                first = false;
                quote(sb, e.getKey());
                sb.append(": ");
                writeCompact(sb, e.getValue());
            }
            sb.append('}');
        } else if (v instanceof List) {
            sb.append('[');
            List<Object> l = (List<Object>) v;
            for (int i = 0; i < l.size(); i++) {
                if (i > 0) sb.append(", ");
                writeCompact(sb, l.get(i));
            }
            sb.append(']');
        } else {
            write(sb, v, 0);
        }
    }

    private static void indent(StringBuilder sb, int level) {
        for (int i = 0; i < level; i++) sb.append("  ");
    }

    @SuppressWarnings("unchecked")
    private static void write(StringBuilder sb, Object v, int level) {
        if (v == null) {
            sb.append("null");
        } else if (v instanceof Raw) {
            sb.append(((Raw) v).text);
        } else if (v instanceof String) {
            quote(sb, (String) v);
        } else if (v instanceof Number || v instanceof Boolean) {
            if (v instanceof Double && ((Double) v) == Math.rint((Double) v) && !Double.isInfinite((Double) v)
                    && Math.abs((Double) v) < 1e15) {
                sb.append(((Double) v).longValue());
            } else {
                sb.append(v);
            }
        } else if (v instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) v;
            if (m.isEmpty()) { sb.append("{}"); return; }
            sb.append("{\n");
            Iterator<Map.Entry<String, Object>> it = m.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Object> e = it.next();
                indent(sb, level + 1);
                quote(sb, e.getKey());
                sb.append(": ");
                write(sb, e.getValue(), level + 1);
                if (it.hasNext()) sb.append(',');
                sb.append('\n');
            }
            indent(sb, level);
            sb.append('}');
        } else if (v instanceof List) {
            List<Object> l = (List<Object>) v;
            if (l.isEmpty()) { sb.append("[]"); return; }
            sb.append("[\n");
            for (int i = 0; i < l.size(); i++) {
                indent(sb, level + 1);
                write(sb, l.get(i), level + 1);
                if (i < l.size() - 1) sb.append(',');
                sb.append('\n');
            }
            indent(sb, level);
            sb.append(']');
        } else {
            quote(sb, v.toString());
        }
    }

    /** 문자열을 JSON 규칙대로 이스케이프해 따옴표로 감싼다 (한글은 그대로 출력) */
    private static void quote(StringBuilder sb, String str) {
        sb.append('"');
        for (int i = 0; i < str.length(); i++) {
            char c = str.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
    }

    // ------------------------------------------------------------------ Map 접근 헬퍼
    // 파싱 결과(Map<String,Object>)에서 타입을 안전하게 꺼내기 위한 함수들. 값이 없거나 타입이 다르면 기본값.

    public static String str(Map<String, Object> m, String key, String def) {
        Object v = m == null ? null : m.get(key);
        return v == null ? def : v.toString();
    }

    public static int integer(Map<String, Object> m, String key, int def) {
        Object v = m == null ? null : m.get(key);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try { return Integer.parseInt(((String) v).trim()); } catch (NumberFormatException ignored) { }
        }
        return def;
    }

    public static boolean bool(Map<String, Object> m, String key, boolean def) {
        Object v = m == null ? null : m.get(key);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof String) return Boolean.parseBoolean((String) v);
        return def;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> obj(Object v) {
        return v instanceof Map ? (Map<String, Object>) v : null;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> arr(Object v) {
        return v instanceof List ? (List<Object>) v : new ArrayList<>();
    }
}

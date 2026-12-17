package com.batchrunner.core;

import com.batchrunner.model.KeyValue;
import com.batchrunner.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 본문 그리드(키 경로 · 타입 · 값 목록) ↔ JSON 본문 변환.
 *
 * <p>파라미터 탭처럼 한 줄에 하나씩 값을 넣으면 실행할 때 JSON 객체로 조립해 보낸다.
 * <pre>
 *   키 경로              타입       값                 →  결과
 *   batchId              문자열     CMPN0011              "batchId": "CMPN0011"
 *   baseDate             문자열     {{date-1d}}           "baseDate": "20261215"   (변수는 실행 시 치환)
 *   retryCount           숫자       3                     "retryCount": 3
 *   force                참/거짓    true                  "force": true
 *   targets              목록       A01, A02              "targets": ["A01", "A02"]
 *   ids                  숫자 목록  1, 2, 3               "ids": [1, 2, 3]
 *   option.mode          문자열     FULL                  "option": {"mode": "FULL"}
 *   items[0].code        문자열     X                     "items": [{"code": "X"}]
 *   tags[]               문자열     a                     "tags": ["a"]   (같은 키 여러 줄 = 배열에 차례로 추가)
 *   extra                JSON       {"a":1}               "extra": {"a": 1}
 * </pre>
 * 변수 치환 → 타입 변환 순서이므로 숫자 타입 값에 {{변수}} 를 써도 치환된 결과가 숫자로 들어간다.
 */
public final class BodyGrid {

    // 타입 코드 (KeyValue.type 에 저장)
    public static final String STRING = "string";
    public static final String NUMBER = "number";
    public static final String BOOLEAN = "boolean";
    public static final String NULL = "null";
    public static final String LIST = "list";
    public static final String NUMLIST = "numlist";
    public static final String JSON = "json";
    public static final String AUTO = "auto";

    /** 화면 표시 순서 */
    public static final String[] TYPES = {STRING, NUMBER, BOOLEAN, LIST, NUMLIST, JSON, NULL, AUTO};

    private static final Pattern NUM = Pattern.compile("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?");
    private static final Pattern VAR = Pattern.compile("\\{\\{[^{}]*\\}\\}");
    /** fromJson 에서 따옴표 없는 {{변수}} 자리를 표시하는 접두 문자 */
    private static final char MARK = '\u0001';

    private BodyGrid() { }

    /** 타입 코드 → 화면 이름 */
    public static String label(String type) {
        switch (normalize(type)) {
            case NUMBER: return "숫자";
            case BOOLEAN: return "참/거짓";
            case NULL: return "null";
            case LIST: return "목록";
            case NUMLIST: return "숫자 목록";
            case JSON: return "JSON";
            case AUTO: return "자동";
            default: return "문자열";
        }
    }

    /** 화면 이름 또는 코드 → 코드 (모르면 문자열) */
    public static String fromLabel(String s) {
        if (s == null) return STRING;
        for (String t : TYPES) if (t.equalsIgnoreCase(s.trim()) || label(t).equals(s.trim())) return t;
        return STRING;
    }

    private static String normalize(String type) {
        if (type == null || type.isEmpty()) return STRING;
        for (String t : TYPES) if (t.equals(type)) return t;
        return STRING;
    }

    // ------------------------------------------------------------------ 그리드 → JSON

    /**
     * 실행용: 각 줄의 키·값에 변수를 치환한 뒤 타입대로 바꿔 JSON 본문을 만든다.
     *
     * @param resolve {{변수}} 치환기
     * @param errors  잘못된 값(숫자 타입에 글자 등)을 여기에 모은다. 비어 있지 않으면 호출하지 않아야 한다
     * @return 사용(체크)된 줄이 없으면 빈 문자열
     */
    public static String build(List<KeyValue> fields, UnaryOperator<String> resolve, List<String> errors) {
        Map<String, Object> root = assemble(fields, resolve, errors);
        return root == null ? "" : Json.write(root);
    }

    /**
     * 화면용: 변수를 치환하지 않고 JSON 텍스트로 바꾼다 ("JSON 직접 입력" 으로 전환·미리보기).
     * 숫자·참/거짓·자동·JSON 타입 값에 {{변수}} 가 있으면 따옴표 없이 그대로 둔다 (예: "count": {{n}}).
     */
    public static String toJsonText(List<KeyValue> fields, List<String> errors) {
        Map<String, Object> root = assemble(fields, null, errors);
        return root == null ? "" : Json.write(root);
    }

    private static Map<String, Object> assemble(List<KeyValue> fields, UnaryOperator<String> resolve, List<String> errors) {
        Map<String, Object> root = new LinkedHashMap<>();
        boolean any = false;
        int row = 0;
        for (KeyValue kv : fields) {
            row++;
            if (!kv.isEnabled() || kv.getKey().trim().isEmpty()) continue;
            any = true;
            String key = resolve == null ? kv.getKey().trim() : resolve.apply(kv.getKey().trim());
            String raw = kv.getValue() == null ? "" : kv.getValue();
            String value = resolve == null ? raw : resolve.apply(raw);
            try {
                Object v = resolve == null && raw.contains("{{") ? textValue(kv.getType(), raw) : convert(kv.getType(), value);
                put(root, parsePath(key), v);
            } catch (IllegalArgumentException e) {
                errors.add(row + "행 '" + kv.getKey().trim() + "': " + e.getMessage());
            }
        }
        return any ? root : null;
    }

    /** 변수가 남아 있는 값의 텍스트 표현 (따옴표가 필요 없는 타입은 원문 그대로) */
    private static Object textValue(String type, String raw) {
        switch (normalize(type)) {
            case NUMBER: case BOOLEAN: case AUTO: case JSON:
                return new Json.Raw(raw.trim());
            case NUMLIST:
                if (raw.trim().startsWith("[")) return new Json.Raw(raw.trim());
                List<Object> l = new ArrayList<>();
                for (String s : splitList(raw)) l.add(NUM.matcher(s).matches() ? Json.parse(s) : new Json.Raw(s));
                return l;
            case LIST:
                if (raw.trim().startsWith("[")) return new Json.Raw(raw.trim());
                return new ArrayList<Object>(splitList(raw));
            default:
                return convert(type, raw);
        }
    }

    /** 값 하나를 타입대로 자바 객체로 (Json.write 가 출력할 수 있는 형태) */
    public static Object convert(String type, String value) {
        String v = value == null ? "" : value;
        String t = v.trim();
        switch (normalize(type)) {
            case NUMBER:
                if (!NUM.matcher(t).matches()) throw new IllegalArgumentException("숫자가 아닙니다: \"" + v + "\"");
                return Json.parse(t);
            case BOOLEAN: {
                String b = t.toLowerCase(Locale.ROOT);
                if (b.equals("true") || b.equals("y") || b.equals("yes") || b.equals("1")) return Boolean.TRUE;
                if (b.equals("false") || b.equals("n") || b.equals("no") || b.equals("0")) return Boolean.FALSE;
                throw new IllegalArgumentException("참/거짓은 true 또는 false 로 입력하세요: \"" + v + "\"");
            }
            case NULL:
                return null;
            case LIST: {
                if (t.startsWith("[")) return parseArray(t);
                return new ArrayList<Object>(splitList(v));
            }
            case NUMLIST: {
                if (t.startsWith("[")) return parseArray(t);
                List<Object> l = new ArrayList<>();
                for (String s : splitList(v)) {
                    if (!NUM.matcher(s).matches()) throw new IllegalArgumentException("숫자 목록에 숫자가 아닌 값이 있습니다: \"" + s + "\"");
                    l.add(Json.parse(s));
                }
                return l;
            }
            case JSON:
                if (t.isEmpty()) throw new IllegalArgumentException("JSON 값이 비어 있습니다");
                try {
                    return Json.parse(t);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("JSON 오류 - " + e.getMessage());
                }
            case AUTO:
                if (t.equals("true") || t.equals("false")) return Boolean.valueOf(t);
                if (t.equals("null")) return null;
                if (NUM.matcher(t).matches()) return Json.parse(t);
                if ((t.startsWith("{") || t.startsWith("[")) && Json.validate(t) == null) return Json.parse(t);
                return v;
            default:
                return v;
        }
    }

    private static Object parseArray(String t) {
        Object o;
        try {
            o = Json.parse(t);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("목록(JSON 배열) 오류 - " + e.getMessage());
        }
        if (!(o instanceof List)) throw new IllegalArgumentException("목록은 a, b, c 또는 [\"a\",\"b\"] 형식이어야 합니다");
        return o;
    }

    /** "a, b, c" → [a, b, c]. 빈 값이면 빈 목록. 줄바꿈도 구분자로 인정 */
    static List<String> splitList(String v) {
        List<String> out = new ArrayList<>();
        if (v == null || v.trim().isEmpty()) return out;
        for (String s : v.split("[,\\r\\n]")) {
            String x = s.trim();
            if (!x.isEmpty()) out.add(x);
        }
        return out;
    }

    // ------------------------------------------------------------------ 키 경로

    /** 경로 조각: 문자열 = 객체 키, Integer = 배열 위치, APPEND = 배열 끝에 추가 */
    private static final Object APPEND = new Object();

    /** "option.mode" / "items[0].code" / "tags[]" → 조각 목록 */
    static List<Object> parsePath(String key) {
        List<Object> out = new ArrayList<>();
        StringBuilder name = new StringBuilder();
        int i = 0;
        while (i < key.length()) {
            char c = key.charAt(i);
            if (c == '.') {
                if (name.length() == 0 && (out.isEmpty() || !(out.get(out.size() - 1) instanceof Integer || out.get(out.size() - 1) == APPEND))) {
                    throw new IllegalArgumentException("키 경로가 잘못되었습니다 (빈 이름): " + key);
                }
                if (name.length() > 0) { out.add(name.toString()); name.setLength(0); }
                i++;
            } else if (c == '[') {
                if (name.length() > 0) { out.add(name.toString()); name.setLength(0); }
                int end = key.indexOf(']', i);
                if (end < 0) throw new IllegalArgumentException("']' 가 없습니다: " + key);
                String idx = key.substring(i + 1, end).trim();
                if (idx.isEmpty()) out.add(APPEND);
                else {
                    try {
                        out.add(Integer.parseInt(idx));
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("배열 위치는 숫자여야 합니다: [" + idx + "]");
                    }
                }
                i = end + 1;
            } else {
                name.append(c);
                i++;
            }
        }
        if (name.length() > 0) out.add(name.toString());
        if (out.isEmpty() || !(out.get(0) instanceof String)) throw new IllegalArgumentException("키는 이름으로 시작해야 합니다: " + key);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void put(Map<String, Object> root, List<Object> path, Object value) {
        Object cur = root;
        for (int i = 0; i < path.size(); i++) {
            Object seg = path.get(i);
            boolean last = i == path.size() - 1;
            Object next = last ? null : path.get(i + 1);
            if (seg instanceof String) {
                Map<String, Object> m = (Map<String, Object>) cur;
                String k = (String) seg;
                if (last) {
                    if (m.containsKey(k) && (m.get(k) instanceof Map || m.get(k) instanceof List)) {
                        throw new IllegalArgumentException("'" + k + "' 는 이미 하위 값이 있는 객체/배열입니다");
                    }
                    m.put(k, value);
                    return;
                }
                cur = child(m.get(k), next, k);
                m.put(k, cur);
            } else {
                List<Object> l = (List<Object>) cur;
                int idx;
                if (seg == APPEND) {
                    // 마지막 조각이면 새 칸 추가. 중간이면(tags[].name) 새 객체를 하나 추가
                    idx = l.size();
                    l.add(null);
                } else {
                    idx = (Integer) seg;
                    if (idx < 0 || idx > 10000) throw new IllegalArgumentException("배열 위치가 범위를 벗어났습니다: " + idx);
                    while (l.size() <= idx) l.add(null);
                }
                if (last) {
                    if (l.get(idx) instanceof Map || l.get(idx) instanceof List) {
                        throw new IllegalArgumentException("배열 " + idx + "번 칸에는 이미 하위 값이 있습니다");
                    }
                    l.set(idx, value);
                    return;
                }
                cur = child(l.get(idx), next, "[" + idx + "]");
                l.set(idx, cur);
            }
        }
    }

    /** 다음 조각이 이름이면 객체, 위치면 배열이 필요하다. 기존 값이 다른 종류면 오류 */
    private static Object child(Object existing, Object next, String name) {
        boolean wantMap = next instanceof String;
        if (existing == null) return wantMap ? new LinkedHashMap<String, Object>() : new ArrayList<>();
        if (wantMap && existing instanceof Map) return existing;
        if (!wantMap && existing instanceof List) return existing;
        throw new IllegalArgumentException("'" + name + "' 에 이미 다른 종류의 값이 있습니다");
    }

    // ------------------------------------------------------------------ JSON → 그리드

    /**
     * JSON 본문 텍스트 → 그리드 줄 목록 ("그리드" 로 전환할 때).
     * 중첩 객체는 a.b, 객체 배열은 items[0].code 로 펼치고, 문자열/숫자만 든 배열은 목록 타입 한 줄로 만든다.
     * 따옴표 없는 {{변수}} (예: "count": {{n}}) 는 자동 타입으로 가져온다.
     *
     * @throws IllegalArgumentException JSON 문법 오류, 또는 최상위가 객체가 아닌 경우
     */
    public static List<KeyValue> fromJson(String text) {
        List<KeyValue> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) return out;
        Object root = Json.parse(markBareVariables(text));
        if (!(root instanceof Map)) throw new IllegalArgumentException("최상위가 객체 { … } 인 JSON 만 그리드로 바꿀 수 있습니다.");
        flatten("", root, out);
        return out;
    }

    /** 문자열 밖에 있는 {{변수}} 를 "\u0001{{변수}}" 문자열로 감싸 JSON 으로 읽을 수 있게 한다 */
    static String markBareVariables(String s) {
        StringBuilder sb = new StringBuilder();
        boolean inStr = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                sb.append(c);
                if (c == '\\' && i + 1 < s.length()) sb.append(s.charAt(++i));
                else if (c == '"') inStr = false;
            } else if (c == '"') {
                inStr = true;
                sb.append(c);
            } else if (c == '{' && s.startsWith("{{", i)) {
                Matcher m = VAR.matcher(s);
                if (m.find(i) && m.start() == i) {
                    sb.append('"').append(MARK).append(m.group().replace("\"", "\\\"")).append('"');
                    i = m.end() - 1;
                } else sb.append(c);
            } else sb.append(c);
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void flatten(String prefix, Object v, List<KeyValue> out) {
        if (v instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) v;
            boolean plainKeys = true;
            for (String k : m.keySet()) if (k.isEmpty() || k.contains(".") || k.contains("[") || k.contains("]")) plainKeys = false;
            if (!prefix.isEmpty() && (m.isEmpty() || !plainKeys)) {
                out.add(KeyValue.typed(prefix, JSON, unmark(Json.writeCompact(m))));
                return;
            }
            if (!plainKeys) throw new IllegalArgumentException("키에 . [ ] 가 들어간 JSON 은 그리드로 바꿀 수 없습니다.");
            for (Map.Entry<String, Object> e : m.entrySet()) {
                flatten(prefix.isEmpty() ? e.getKey() : prefix + "." + e.getKey(), e.getValue(), out);
            }
        } else if (v instanceof List) {
            List<Object> l = (List<Object>) v;
            if (l.isEmpty()) { out.add(KeyValue.typed(prefix, LIST, "")); return; }
            boolean allStr = true, allNum = true, allMap = true;
            for (Object o : l) {
                boolean marked = o instanceof String && !((String) o).isEmpty() && ((String) o).charAt(0) == MARK;
                if (!(o instanceof String) || marked || ((String) o).contains(",") || ((String) o).trim().isEmpty()
                        || !((String) o).trim().equals(o)) allStr = false;
                if (!(o instanceof Number)) allNum = false;
                if (!(o instanceof Map) || ((Map<?, ?>) o).isEmpty()) allMap = false;
            }
            if (allStr) {
                out.add(KeyValue.typed(prefix, LIST, String.join(", ", (List<String>) (List<?>) l)));
            } else if (allNum) {
                List<String> s = new ArrayList<>();
                for (Object o : l) s.add(Json.writeCompact(o));
                out.add(KeyValue.typed(prefix, NUMLIST, String.join(", ", s)));
            } else if (allMap) {
                for (int i = 0; i < l.size(); i++) flatten(prefix + "[" + i + "]", l.get(i), out);
            } else {
                out.add(KeyValue.typed(prefix, JSON, unmark(Json.writeCompact(l))));
            }
        } else if (v instanceof String) {
            String s = (String) v;
            if (!s.isEmpty() && s.charAt(0) == MARK) out.add(KeyValue.typed(prefix, AUTO, s.substring(1)));
            else out.add(KeyValue.typed(prefix, STRING, s));
        } else if (v instanceof Number) {
            out.add(KeyValue.typed(prefix, NUMBER, Json.writeCompact(v)));
        } else if (v instanceof Boolean) {
            out.add(KeyValue.typed(prefix, BOOLEAN, v.toString()));
        } else {
            out.add(KeyValue.typed(prefix, NULL, ""));
        }
    }

    /** writeCompact 결과에 남은 "\u0001{{x}}" 를 {{x}} 로 되돌린다 */
    private static String unmark(String s) {
        return s.replaceAll("\"\\\\u0001(\\{\\{[^{}]*\\}\\})\"", "$1");
    }
}

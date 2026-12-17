package com.batchrunner.model;

import com.batchrunner.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 이름-값 한 줄. 헤더, 쿼리 파라미터, 환경 변수, 공통 헤더에 공통으로 쓴다.
 * Postman 처럼 줄마다 사용 여부(enabled)를 두어 지우지 않고 잠시 끌 수 있다.
 */
public class KeyValue {
    private String key = "";
    private String value = "";
    /** false 면 요청/치환에서 무시 */
    private boolean enabled = true;
    /**
     * 값의 JSON 타입. 본문 그리드(BodyGrid)에서만 쓴다: string / number / boolean / null / list / numlist / json / auto.
     * 헤더·파라미터·변수에서는 빈 값 (저장 파일에도 쓰지 않음)
     */
    private String type = "";

    public KeyValue() { }

    public KeyValue(String key, String value) {
        this(key, value, true);
    }

    public KeyValue(String key, String value, boolean enabled) {
        this.key = key == null ? "" : key;
        this.value = value == null ? "" : value;
        this.enabled = enabled;
    }

    public String getKey() { return key; }
    public void setKey(String key) { this.key = key == null ? "" : key; }
    public String getValue() { return value; }
    public void setValue(String value) { this.value = value == null ? "" : value; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type == null ? "" : type; }

    /** 본문 그리드용 생성 헬퍼 */
    public static KeyValue typed(String key, String type, String value) {
        KeyValue kv = new KeyValue(key, value, true);
        kv.setType(type);
        return kv;
    }

    public KeyValue copy() {
        KeyValue kv = new KeyValue(key, value, enabled);
        kv.type = type;
        return kv;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("value", value);
        m.put("enabled", enabled);
        if (!type.isEmpty()) m.put("type", type);
        return m;
    }

    public static KeyValue fromMap(Map<String, Object> m) {
        KeyValue kv = new KeyValue(Json.str(m, "key", ""), Json.str(m, "value", ""), Json.bool(m, "enabled", true));
        kv.setType(Json.str(m, "type", ""));
        return kv;
    }

    // ---- JSON 변환 헬퍼 (목록 단위)

    public static List<Object> toList(List<KeyValue> list) {
        List<Object> out = new ArrayList<>();
        for (KeyValue kv : list) out.add(kv.toMap());
        return out;
    }

    public static List<KeyValue> fromList(Object o) {
        List<KeyValue> out = new ArrayList<>();
        for (Object e : Json.arr(o)) {
            Map<String, Object> m = Json.obj(e);
            if (m != null) out.add(fromMap(m));
        }
        return out;
    }

    public static List<KeyValue> copyList(List<KeyValue> list) {
        List<KeyValue> out = new ArrayList<>();
        for (KeyValue kv : list) out.add(kv.copy());
        return out;
    }
}

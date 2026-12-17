package com.batchrunner.importer;

import com.batchrunner.model.BatchJob;
import com.batchrunner.model.KeyValue;
import com.batchrunner.util.Json;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Postman Collection(v2.0/v2.1) / Environment JSON 가져오기.
 *
 * <h3>Postman 에서 내보내는 방법</h3>
 * 컬렉션 ⋯ 메뉴 → Export → Collection v2.1 / 환경 ⋯ 메뉴 → Export
 *
 * <h3>변환 규칙</h3>
 * <ul>
 *   <li>요청 하나 = 작업 하나. 작업 ID = 요청 이름, 폴더 경로 = 그룹(폴더 밖 요청은 컬렉션 이름)</li>
 *   <li>URL 의 쿼리스트링 → 파라미터 탭 (disabled 항목은 사용 해제 상태로)</li>
 *   <li>헤더 그대로, 본문은 raw / urlencoded / graphql 지원 (form-data, 파일 업로드는 미지원)</li>
 *   <li>인증: 요청 → 상위 폴더 → 컬렉션 순으로 상속. bearer / basic / apikey(헤더) 를 Authorization 등 헤더로 변환</li>
 *   <li>컬렉션 변수 → 환경 변수. Postman 과 같은 {{변수}} 문법이라 값만 맞추면 그대로 동작</li>
 *   <li>Postman 에는 스케줄 정보가 없으므로 크론은 별도로 입력해야 한다 (엑셀 표 붙여넣기 활용)</li>
 * </ul>
 */
public final class PostmanImporter {

    public static class Result {
        public final List<BatchJob> jobs = new ArrayList<>();
        public final List<KeyValue> variables = new ArrayList<>();
        public final List<String> warnings = new ArrayList<>();
    }

    private PostmanImporter() { }

    /**
     * 컬렉션 JSON 을 해석한다. Environment 파일을 넣어도 자동 판별해 변수만 돌려준다.
     *
     * @throws IllegalArgumentException JSON 오류 또는 Postman 형식이 아님
     */
    public static Result importCollection(String jsonText) {
        Map<String, Object> root = Json.obj(Json.parse(jsonText));
        if (root == null) throw new IllegalArgumentException("Postman JSON 형식이 아닙니다.");
        Result res = new Result();
        // Environment 파일인 경우
        if (root.containsKey("values") && !root.containsKey("item")) {
            res.variables.addAll(importEnvironmentValues(root));
            return res;
        }
        if (!root.containsKey("item")) throw new IllegalArgumentException("Postman Collection(v2.x) 파일이 아닙니다. (item 항목 없음)");
        for (Object o : Json.arr(root.get("variable"))) {
            Map<String, Object> v = Json.obj(o);
            if (v != null) res.variables.add(new KeyValue(Json.str(v, "key", ""), Json.str(v, "value", ""), !Json.bool(v, "disabled", false)));
        }
        walk(Json.arr(root.get("item")), "", Json.obj(root.get("auth")), res);
        // 그룹 = Postman 폴더 경로. 폴더 밖 요청은 컬렉션 이름으로 묶는다
        Map<String, Object> info = Json.obj(root.get("info"));
        String collection = info == null ? "" : Json.str(info, "name", "").trim();
        for (BatchJob j : res.jobs) if (j.getGroup().isEmpty()) j.setGroup(collection);
        return res;
    }

    public static List<KeyValue> importEnvironmentValues(Map<String, Object> root) {
        List<KeyValue> out = new ArrayList<>();
        for (Object o : Json.arr(root.get("values"))) {
            Map<String, Object> v = Json.obj(o);
            if (v != null) out.add(new KeyValue(Json.str(v, "key", ""), Json.str(v, "value", ""), Json.bool(v, "enabled", true)));
        }
        return out;
    }

    /** item 트리를 재귀로 돈다. item 안에 item 이 있으면 폴더, request 가 있으면 요청 */
    private static void walk(List<Object> items, String folder, Map<String, Object> inheritedAuth, Result res) {
        for (Object o : items) {
            Map<String, Object> it = Json.obj(o);
            if (it == null) continue;
            String name = Json.str(it, "name", "").trim();
            Map<String, Object> auth = it.containsKey("auth") ? Json.obj(it.get("auth")) : inheritedAuth;
            if (it.containsKey("item")) {
                walk(Json.arr(it.get("item")), folder.isEmpty() ? name : folder + "/" + name, auth, res);
                continue;
            }
            Map<String, Object> req = Json.obj(it.get("request"));
            if (req == null) {
                Object r = it.get("request");
                if (r instanceof String) { // v2.0 축약형: "request": "http://..."
                    req = new java.util.LinkedHashMap<>();
                    req.put("url", r);
                } else continue;
            }
            Map<String, Object> reqAuth = req.containsKey("auth") ? Json.obj(req.get("auth")) : auth;
            res.jobs.add(toJob(name, folder, req, reqAuth, res.warnings));
        }
    }

    private static BatchJob toJob(String name, String folder, Map<String, Object> req, Map<String, Object> auth, List<String> warnings) {
        BatchJob job = new BatchJob();
        job.setId(name.isEmpty() ? "request" : name);
        job.setDescription(Json.str(req, "description", ""));
        job.setMemo(folder.isEmpty() ? "Postman 가져오기" : "Postman: " + folder);
        job.setGroup(folder);
        job.setMethod(Json.str(req, "method", "GET"));

        // URL + query
        Object url = req.get("url");
        String raw;
        List<KeyValue> params = new ArrayList<>();
        if (url instanceof String) {
            raw = (String) url;
        } else {
            Map<String, Object> u = Json.obj(url);
            raw = u == null ? "" : Json.str(u, "raw", "");
            if (u != null && u.containsKey("query")) {
                for (Object q : Json.arr(u.get("query"))) {
                    Map<String, Object> qm = Json.obj(q);
                    if (qm != null) params.add(new KeyValue(Json.str(qm, "key", ""), Json.str(qm, "value", ""), !Json.bool(qm, "disabled", false)));
                }
                int qi = raw.indexOf('?');
                if (qi >= 0) raw = raw.substring(0, qi);
            }
        }
        if (params.isEmpty()) {
            int qi = raw.indexOf('?');
            if (qi >= 0) {
                for (String pair : raw.substring(qi + 1).split("&")) {
                    if (pair.isEmpty()) continue;
                    int eq = pair.indexOf('=');
                    params.add(eq < 0 ? new KeyValue(pair, "") : new KeyValue(pair.substring(0, eq), pair.substring(eq + 1)));
                }
                raw = raw.substring(0, qi);
            }
        }
        job.setUrl(raw);
        job.setParams(params);

        // headers
        List<KeyValue> headers = new ArrayList<>();
        Object hdr = req.get("header");
        for (Object h : Json.arr(hdr)) {
            Map<String, Object> hm = Json.obj(h);
            if (hm != null) headers.add(new KeyValue(Json.str(hm, "key", ""), Json.str(hm, "value", ""), !Json.bool(hm, "disabled", false)));
        }
        addAuth(auth, headers, job.getId(), warnings);
        job.setHeaders(headers);

        // body
        Map<String, Object> body = Json.obj(req.get("body"));
        if (body != null) {
            String mode = Json.str(body, "mode", "raw");
            if (mode.equals("raw")) {
                job.setBody(Json.str(body, "raw", ""));
            } else if (mode.equals("urlencoded")) {
                StringBuilder sb = new StringBuilder();
                for (Object p : Json.arr(body.get("urlencoded"))) {
                    Map<String, Object> pm = Json.obj(p);
                    if (pm == null || Json.bool(pm, "disabled", false)) continue;
                    if (sb.length() > 0) sb.append('&');
                    sb.append(Json.str(pm, "key", "")).append('=').append(Json.str(pm, "value", ""));
                }
                job.setBody(sb.toString());
                if (!hasHeader(headers, "Content-Type")) headers.add(new KeyValue("Content-Type", "application/x-www-form-urlencoded"));
            } else if (mode.equals("graphql")) {
                Map<String, Object> g = Json.obj(body.get("graphql"));
                Map<String, Object> gq = new java.util.LinkedHashMap<>();
                gq.put("query", Json.str(g, "query", ""));
                job.setBody(Json.write(gq));
            } else {
                warnings.add("[" + job.getId() + "] 본문 형식 '" + mode + "' 은(는) 지원하지 않아 본문을 비웠습니다.");
            }
        }
        return job;
    }

    /** Postman 인증 설정을 헤더로 변환. 이미 Authorization 헤더가 있으면 손대지 않는다 */
    private static void addAuth(Map<String, Object> auth, List<KeyValue> headers, String id, List<String> warnings) {
        if (auth == null || hasHeader(headers, "Authorization")) return;
        String type = Json.str(auth, "type", "");
        if (type.equals("noauth") || type.isEmpty()) return;
        Map<String, String> p = new java.util.HashMap<>();
        for (Object o : Json.arr(auth.get(type))) {
            Map<String, Object> m = Json.obj(o);
            if (m != null) p.put(Json.str(m, "key", ""), Json.str(m, "value", ""));
        }
        switch (type) {
            case "bearer":
                headers.add(new KeyValue("Authorization", "Bearer " + p.getOrDefault("token", "")));
                break;
            case "basic": {
                String u = p.getOrDefault("username", ""), pw = p.getOrDefault("password", "");
                if ((u + pw).contains("{{")) {
                    warnings.add("[" + id + "] Basic 인증에 변수가 있어 자동 변환하지 못했습니다. Authorization 헤더를 직접 입력하세요.");
                } else {
                    headers.add(new KeyValue("Authorization", "Basic " + Base64.getEncoder()
                            .encodeToString((u + ":" + pw).getBytes(StandardCharsets.UTF_8))));
                }
                break;
            }
            case "apikey":
                if (!"query".equals(p.get("in"))) headers.add(new KeyValue(p.getOrDefault("key", "X-API-KEY"), p.getOrDefault("value", "")));
                else warnings.add("[" + id + "] 쿼리스트링 API Key 인증은 파라미터에 직접 추가하세요.");
                break;
            default:
                warnings.add("[" + id + "] 인증 방식 '" + type + "' 은(는) 지원하지 않습니다. 헤더를 직접 입력하세요.");
        }
    }

    private static boolean hasHeader(List<KeyValue> headers, String name) {
        for (KeyValue kv : headers) if (kv.getKey().equalsIgnoreCase(name)) return true;
        return false;
    }
}

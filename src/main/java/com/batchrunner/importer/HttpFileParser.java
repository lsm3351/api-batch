package com.batchrunner.importer;

import com.batchrunner.model.BatchJob;
import com.batchrunner.model.KeyValue;
import com.batchrunner.util.Json;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * IntelliJ HTTP Client 형식(.http / .rest 파일)을 작업 목록으로 변환한다.
 *
 * <p>IntelliJ 에디터에서 쓰는 요청 파일을 그대로 붙여넣거나 파일로 열면 요청마다 작업 1개가 만들어진다.
 * 변수 문법 {{baseUrl}} 이 이 프로그램과 같으므로 그대로 쓸 수 있다.
 *
 * <pre>
 * &#64;baseUrl = http://10.0.0.1:8080          ← 파일 변수 → 환경 변수로 추가
 *
 * ### 모바일 캠페인 연동                    ← ### 뒤 = 요청 제목 (작업 설명)
 * # &#64;name MOB0002_DA_WMS_CMPN_IF          ← 작업 ID (없으면 제목, 그것도 없으면 URL 마지막 경로)
 * # &#64;timeout 600                          ← 응답 타임아웃(초). 단위 s / m / ms 가능
 * POST {{baseUrl}}/batch/run?fromDate={{date-1d:yyyyMMdd}} HTTP/1.1
 * Content-Type: application/json
 * Authorization: Bearer {{token}}
 *
 * {"jobId": "MOB0002"}                      ← 빈 줄 다음부터 본문
 *
 * > {% client.test(...) %}                  ← 응답 처리 스크립트는 무시
 * </pre>
 *
 * <ul>
 *   <li>요청 구분: ### 로 시작하는 줄. 주석: # 또는 // 로 시작하는 줄 (요청 줄과 헤더 영역에서)</li>
 *   <li>요청 줄: "METHOD URL [HTTP/버전]". METHOD 를 생략하면 GET.
 *       URL 다음 줄을 들여쓰기하고 ? 나 &amp; 로 시작하면 쿼리스트링을 이어 쓴 것으로 본다.</li>
 *   <li>쿼리스트링은 파라미터 탭으로 분리한다 (cURL 붙여넣기와 동일)</li>
 *   <li>"Authorization: Basic 사용자 비밀번호" (IntelliJ 축약형) 는 Base64 로 바꿔 넣는다</li>
 *   <li>지원하지 않아 건너뛰는 것 (경고로 알려줌): &lt; ./파일 본문, 응답 처리 스크립트(&gt; ...),
 *       응답 저장(&gt;&gt;), 이전 응답 비교(&lt;&gt;), HEAD/OPTIONS 등 이 프로그램에 없는 메서드</li>
 * </ul>
 * 환경 파일(http-client.env.json)은 {@link #parseEnvironments(String)} 로 읽는다.
 */
public final class HttpFileParser {

    private HttpFileParser() { }

    /** 가져오기 결과 */
    public static final class Result {
        public final List<BatchJob> jobs = new ArrayList<>();
        /** 파일 안의 "@이름 = 값" 변수 */
        public final List<KeyValue> variables = new ArrayList<>();
        public final List<String> warnings = new ArrayList<>();
    }

    private static final Set<String> HTTP_METHODS = new HashSet<>(Arrays.asList(
            "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "TRACE", "CONNECT"));
    private static final Set<String> SUPPORTED = new HashSet<>(Arrays.asList(BatchJob.METHODS));
    /** "@name = value" (파일 변수) */
    private static final Pattern FILE_VAR = Pattern.compile("^@([A-Za-z_][\\w.\\-]*)\\s*=\\s*(.*)$");
    /** "# @name xxx", "// @timeout 600" (요청 지시자) */
    private static final Pattern DIRECTIVE = Pattern.compile("^(?:#|//)\\s*@([\\w\\-]+)\\s*(.*)$");
    /** 요청 줄 끝의 " HTTP/1.1", " HTTP/2" */
    private static final Pattern HTTP_VERSION = Pattern.compile("\\s+HTTP/\\d(\\.\\d)?\\s*$", Pattern.CASE_INSENSITIVE);

    /**
     * .http 파일 내용 → 작업 목록.
     *
     * @throws IllegalArgumentException 요청을 하나도 찾지 못한 경우
     */
    public static Result parse(String text) {
        Result res = new Result();
        if (text == null) text = "";
        if (!text.isEmpty() && text.charAt(0) == '﻿') text = text.substring(1);
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);

        // ### 줄을 기준으로 블록을 나눈다 (첫 ### 이전 부분도 하나의 블록: 요청이 하나뿐인 파일)
        List<String> titles = new ArrayList<>();
        List<List<String>> blocks = new ArrayList<>();
        titles.add("");
        blocks.add(new ArrayList<>());
        for (String line : lines) {
            if (line.trim().startsWith("###")) {
                titles.add(line.trim().substring(3).trim());
                blocks.add(new ArrayList<>());
            } else {
                blocks.get(blocks.size() - 1).add(line);
            }
        }

        Set<String> usedIds = new HashSet<>();
        for (int b = 0; b < blocks.size(); b++) {
            BatchJob job = parseBlock(titles.get(b), blocks.get(b), res);
            if (job == null) continue;
            // 같은 파일 안에서 ID 가 겹치면 _2, _3 … 을 붙인다
            String id = job.getId();
            int n = 2;
            while (usedIds.contains(id)) id = job.getId() + "_" + n++;
            job.setId(id);
            usedIds.add(id);
            res.jobs.add(job);
        }
        if (res.jobs.isEmpty()) {
            throw new IllegalArgumentException("요청을 찾지 못했습니다. 'GET http://...' 또는 'POST {{baseUrl}}/...' 형태의 요청 줄이 있어야 합니다.");
        }
        return res;
    }

    /** 블록 하나(### 와 다음 ### 사이) → 작업 1개. 요청 줄이 없으면(변수/주석만 있는 블록) null */
    private static BatchJob parseBlock(String title, List<String> lines, Result res) {
        String name = "";
        int timeoutSec = 0;
        int i = 0;

        // 1) 요청 줄 앞: 빈 줄, 주석, 지시자(@name, @timeout), 파일 변수
        String requestLine = null;
        for (; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (t.isEmpty()) continue;
            Matcher d = DIRECTIVE.matcher(t);
            if (d.matches()) {
                String key = d.group(1).toLowerCase(Locale.ROOT);
                String val = d.group(2).trim();
                if (val.startsWith("=")) val = val.substring(1).trim();   // "# @name = xxx" 형태도 허용
                if (key.equals("name")) name = val;
                else if (key.equals("timeout")) timeoutSec = seconds(val);
                continue;
            }
            if (t.startsWith("#") || t.startsWith("//")) continue;
            Matcher v = FILE_VAR.matcher(t);
            if (v.matches()) {
                addVariable(res.variables, v.group(1), v.group(2).trim());
                continue;
            }
            requestLine = t;
            i++;
            break;
        }
        if (requestLine == null) return null;

        // 2) 요청 줄: [METHOD] URL [HTTP/x]
        String line = HTTP_VERSION.matcher(requestLine).replaceFirst("");
        String method = "GET";
        String url = line;
        int sp = line.indexOf(' ');
        if (sp > 0 && HTTP_METHODS.contains(line.substring(0, sp).toUpperCase(Locale.ROOT))) {
            method = line.substring(0, sp).toUpperCase(Locale.ROOT);
            url = line.substring(sp + 1).trim();
        } else if (HTTP_METHODS.contains(line.toUpperCase(Locale.ROOT))) {
            res.warnings.add(label(title, name) + ": URL 이 없는 요청 줄이라 건너뜀");
            return null;
        }
        // 들여쓴 다음 줄의 ?a=1 / &b=2 는 쿼리스트링 이어쓰기
        while (i < lines.size()) {
            String raw = lines.get(i);
            String t = raw.trim();
            if (!raw.isEmpty() && Character.isWhitespace(raw.charAt(0)) && (t.startsWith("?") || t.startsWith("&"))) {
                url += t;
                i++;
            } else {
                break;
            }
        }

        // 3) 헤더: 빈 줄이 나올 때까지 "이름: 값"
        List<KeyValue> headers = new ArrayList<>();
        for (; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (t.isEmpty()) { i++; break; }
            if (t.startsWith("#") || t.startsWith("//")) continue;
            if (isHandlerLine(t)) break;      // 본문 없이 바로 응답 처리 스크립트가 오는 경우
            int c = t.indexOf(':');
            if (c <= 0) {
                res.warnings.add(label(title, name) + ": 헤더로 해석할 수 없는 줄 무시 → " + t);
                continue;
            }
            headers.add(new KeyValue(t.substring(0, c).trim(), basicAuth(t.substring(0, c).trim(), t.substring(c + 1).trim())));
        }

        // 4) 본문: 나머지. 응답 처리 스크립트/파일 참조는 제외
        StringBuilder body = new StringBuilder();
        boolean inScript = false;
        for (; i < lines.size(); i++) {
            String raw = lines.get(i);
            String t = raw.trim();
            if (inScript) {                   // > {% ... %} 여러 줄 스크립트
                if (t.contains("%}")) inScript = false;
                continue;
            }
            if (t.startsWith("> {%") || t.startsWith(">{%")) {
                if (!t.contains("%}")) inScript = true;
                continue;
            }
            if (isHandlerLine(t)) continue;   // > ./script.js, >> 파일, <> 이전응답
            if (t.startsWith("< ")) {
                res.warnings.add(label(title, name) + ": 파일 본문(" + t + ")은 지원하지 않습니다. 본문을 직접 넣어주세요.");
                continue;
            }
            body.append(raw).append('\n');
        }
        String bodyText = body.toString().replaceAll("\\s+$", "");

        if (!SUPPORTED.contains(method)) {
            res.warnings.add(label(title, name) + ": " + method + " 메서드는 지원하지 않아 GET 으로 바꿨습니다.");
            method = "GET";
        }

        BatchJob job = new BatchJob();
        job.setMethod(method);
        splitQuery(job, url);
        job.setHeaders(headers);
        job.setBody(bodyText);
        if (timeoutSec > 0) job.setTimeoutSec(timeoutSec);

        // ID: @name → ### 제목 → URL 마지막 경로. 설명: @name 이 있으면 제목
        String id = !name.isEmpty() ? name : !title.isEmpty() ? title : lastPathSegment(job.getUrl());
        job.setId(id.trim().replaceAll("\\s+", "_"));
        if (job.getId().isEmpty()) job.setId("REQUEST");
        job.setDescription(!name.isEmpty() ? title : "");
        job.setMemo("IntelliJ HTTP 가져오기");
        return job;
    }

    /** 응답 처리 관련 줄: "> 스크립트", ">> 저장", ">>! 덮어쓰기", "<> 이전 응답" */
    private static boolean isHandlerLine(String t) {
        return t.startsWith("> ") || t.startsWith(">>") || t.startsWith("<>") || t.startsWith(">{%");
    }

    /** URL 의 쿼리스트링을 파라미터 목록으로 분리 */
    private static void splitQuery(BatchJob job, String url) {
        List<KeyValue> params = new ArrayList<>();
        int q = url.indexOf('?');
        if (q >= 0) {
            for (String pair : url.substring(q + 1).split("&")) {
                if (pair.isEmpty()) continue;
                int eq = pair.indexOf('=');
                params.add(eq < 0 ? new KeyValue(decode(pair), "") : new KeyValue(decode(pair.substring(0, eq)), decode(pair.substring(eq + 1))));
            }
            url = url.substring(0, q);
        }
        job.setUrl(url);
        job.setParams(params);
    }

    /** IntelliJ 축약형 "Basic user password" → "Basic base64(user:password)". 이미 인코딩된 값은 그대로 */
    private static String basicAuth(String header, String value) {
        if (!header.equalsIgnoreCase("Authorization")) return value;
        String[] p = value.split("\\s+");
        if (p.length == 3 && p[0].equalsIgnoreCase("Basic")) {
            return "Basic " + Base64.getEncoder().encodeToString((p[1] + ":" + p[2]).getBytes(StandardCharsets.UTF_8));
        }
        return value;
    }

    private static String lastPathSegment(String url) {
        String u = url.replaceAll("/+$", "");
        int s = u.lastIndexOf('/');
        String seg = s >= 0 ? u.substring(s + 1) : u;
        return seg.contains("{{") || seg.contains(":") ? "" : seg;
    }

    /** "600" / "600 s" / "10 m" / "1500 ms" → 초 */
    private static int seconds(String v) {
        Matcher m = Pattern.compile("(\\d+)\\s*(ms|s|m)?", Pattern.CASE_INSENSITIVE).matcher(v);
        if (!m.find()) return 0;
        long n = Long.parseLong(m.group(1));
        String unit = m.group(2) == null ? "s" : m.group(2).toLowerCase(Locale.ROOT);
        long sec = unit.equals("ms") ? Math.max(1, n / 1000) : unit.equals("m") ? n * 60 : n;
        return (int) Math.min(sec, 86400);
    }

    private static String decode(String s) {
        try {
            return java.net.URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String label(String title, String name) {
        return !name.isEmpty() ? name : !title.isEmpty() ? title : "요청";
    }

    private static void addVariable(List<KeyValue> vars, String key, String value) {
        for (KeyValue kv : vars) {
            if (kv.getKey().equals(key)) { kv.setValue(value); return; }
        }
        vars.add(new KeyValue(key, value));
    }

    // ------------------------------------------------------------------ 환경 파일

    /**
     * IntelliJ 환경 파일(http-client.env.json, http-client.private.env.json) → 환경별 변수 목록.
     * <pre>
     * { "$shared": {"token": "abc"},                     ← 모든 환경에 공통 (환경 값이 우선)
     *   "dev":  {"baseUrl": "http://10.0.0.1:8080"},
     *   "prod": {"baseUrl": "http://10.0.0.2:8080"} }
     * </pre>
     * 문자열/숫자/참거짓 값만 가져오고, 객체 값(SSL 설정 등)은 건너뛴다.
     *
     * @return 환경 이름 → 변수 목록 (파일에 적힌 순서)
     * @throws IllegalArgumentException JSON 오류이거나 환경이 없을 때
     */
    public static Map<String, List<KeyValue>> parseEnvironments(String json) {
        Map<String, Object> root = Json.obj(Json.parse(json));
        if (root == null) throw new IllegalArgumentException("환경 파일 형식이 아닙니다. { \"환경이름\": { \"변수\": \"값\" } } 형태여야 합니다.");
        Map<String, Object> shared = Json.obj(root.get("$shared"));
        Map<String, List<KeyValue>> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : root.entrySet()) {
            if (e.getKey().startsWith("$")) continue;
            Map<String, Object> env = Json.obj(e.getValue());
            if (env == null) continue;
            List<KeyValue> vars = new ArrayList<>();
            if (shared != null) addScalars(vars, shared);
            addScalars(vars, env);
            out.put(e.getKey(), vars);
        }
        if (out.isEmpty()) throw new IllegalArgumentException("환경을 찾지 못했습니다.");
        return out;
    }

    private static void addScalars(List<KeyValue> vars, Map<String, Object> m) {
        for (Map.Entry<String, Object> e : m.entrySet()) {
            Object v = e.getValue();
            if (v == null || v instanceof Map || v instanceof List) continue;
            String s = v instanceof Double && ((Double) v) == Math.rint((Double) v) ? String.valueOf(((Double) v).longValue()) : String.valueOf(v);
            addVariable(vars, e.getKey(), s);
        }
    }
}

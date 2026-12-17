package com.batchrunner.model;

import com.batchrunner.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 배치 작업 한 건 = "Postman 요청 하나" + "스케줄(크론)".
 *
 * <ul>
 *   <li>요청: method, url, params(쿼리스트링), headers, body(JSON) — 모든 값에 {{변수}} 사용 가능</li>
 *   <li>스케줄: cron — 누락 회차 계산과 내장 스케줄러에 사용. 없으면 수동 실행만 가능</li>
 *   <li>플래그: enabled(사용) = 일괄/복구 대상, scheduleEnabled(스케줄) = 내장 스케줄러 자동 실행 대상</li>
 * </ul>
 * 설정 파일(JSON) 저장/로드를 위해 toMap/fromMap 을 제공한다.
 *
 * <p>대기열·스케줄러가 작업 객체를 직접 참조하므로, 수정할 때는 객체를 교체하지 말고
 * setter 로 값만 바꿔야 한다 (JobEditorDialog.save 참고).
 */
public class BatchJob {
    /** 화면에서 선택 가능한 HTTP 메서드 */
    public static final String[] METHODS = {"GET", "POST", "PUT", "PATCH", "DELETE"};

    /** 작업 ID (예: CMPN0011_DA_RsrcFile). 대소문자 무시 유일값, CLI --run 에서 사용 */
    private String id = "";
    private String description = "";
    /** 그룹 이름 (예: 모바일, 정산). 빈 값 = 그룹 없음. 목록 화면에서 그룹별로 묶어 보고 그룹 단위로 실행 */
    private String group = "";
    /** 사용 여부: 일괄 실행·누락 복구·스케줄러 대상 */
    private boolean enabled = true;
    /** 이 프로그램의 스케줄러가 크론에 맞춰 자동 실행할지 (서버 스케줄러와 중복 실행 방지를 위해 기본 false) */
    private boolean scheduleEnabled = false;
    private String method = "GET";
    /** 요청 URL (쿼리스트링 제외 권장, 예: {{baseUrl}}/batch/run) */
    private String url = "";
    /** 쿼리스트링 파라미터. 실행 시 URL 인코딩되어 ?k=v&... 로 붙는다 */
    private List<KeyValue> params = new ArrayList<>();
    /** 작업 전용 헤더 (공통 헤더보다 우선) */
    private List<KeyValue> headers = new ArrayList<>();
    /** 요청 본문 (POST/PUT/PATCH). JSON 이면 Content-Type 자동 지정 */
    private String body = "";
    /** 본문 입력 방식: json = JSON 직접 입력(body 사용), grid = 키-값 그리드(bodyFields 를 실행 시 JSON 으로 변환) */
    private String bodyMode = BODY_JSON;
    /** 그리드 방식 본문 (키 경로 · 타입 · 값). 실행 시 BodyGrid.build 로 JSON 본문이 된다 */
    private List<KeyValue> bodyFields = new ArrayList<>();
    public static final String BODY_JSON = "json";
    public static final String BODY_GRID = "grid";
    /** 크론 표현식 (예: 0 0/5 * * * ?). 편집창에서 "매일 21:00" 처럼 입력하면 자동으로 크론으로 바뀐다 */
    private String cron = "";
    /**
     * 한 번 실행 예약 일시 목록 ("yyyy-MM-dd HH:mm"). 스케줄러가 켜져 있으면 그 시각에 한 번 실행하고 목록에서 지운다.
     * 스케줄러 스레드가 지우고 화면이 읽으므로 동시 접근에 안전한 목록을 쓴다.
     */
    private List<String> reservations = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** 0 이면 전역 설정의 기본 타임아웃 사용 */
    private int timeoutSec = 0;
    /** 비어있지 않으면 응답 본문에 이 문자열이 있어야 성공으로 판단 */
    private String successContains = "";
    /** 자유 메모 (가져오기 출처 등) */
    private String memo = "";

    // 실행 결과(저장됨) - 목록 화면 표시용
    private String lastRunAt = "";
    /** 최근 상태: 성공 / 실패 / 중지 */
    private String lastResult = "";
    /** 최근 판정 내용: 예) "HTTP 200 · 실패 판정: result=FAILED" */
    private String lastJudgement = "";

    public String getId() { return id; }
    public void setId(String id) { this.id = id == null ? "" : id.trim(); }
    public String getDescription() { return description; }
    public void setDescription(String d) { this.description = d == null ? "" : d; }
    public String getGroup() { return group; }
    public void setGroup(String g) { this.group = g == null ? "" : g.trim(); }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isScheduleEnabled() { return scheduleEnabled; }
    public void setScheduleEnabled(boolean scheduleEnabled) { this.scheduleEnabled = scheduleEnabled; }
    public String getMethod() { return method; }
    public void setMethod(String method) { this.method = method == null || method.isEmpty() ? "GET" : method.toUpperCase(); }
    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url == null ? "" : url.trim(); }
    public List<KeyValue> getParams() { return params; }
    public void setParams(List<KeyValue> params) { this.params = params; }
    public List<KeyValue> getHeaders() { return headers; }
    public void setHeaders(List<KeyValue> headers) { this.headers = headers; }
    public String getBody() { return body; }
    public void setBody(String body) { this.body = body == null ? "" : body; }
    public String getBodyMode() { return bodyMode; }
    public void setBodyMode(String m) { this.bodyMode = BODY_GRID.equals(m) ? BODY_GRID : BODY_JSON; }
    public boolean isGridBody() { return BODY_GRID.equals(bodyMode); }
    public List<KeyValue> getBodyFields() { return bodyFields; }
    public void setBodyFields(List<KeyValue> f) { this.bodyFields = f == null ? new ArrayList<>() : f; }
    public String getCron() { return cron; }
    public void setCron(String cron) { this.cron = cron == null ? "" : cron.trim(); }
    public List<String> getReservations() { return reservations; }
    public void setReservations(List<String> list) {
        java.util.concurrent.CopyOnWriteArrayList<String> l = new java.util.concurrent.CopyOnWriteArrayList<>();
        if (list != null) for (String r : list) if (r != null && !r.trim().isEmpty() && !l.contains(r.trim())) l.add(r.trim());
        java.util.Collections.sort(l);
        this.reservations = l;
    }
    /** 아직 오지 않은 예약 중 가장 빠른 일시 (없으면 null) */
    public java.time.LocalDateTime nextReservation(java.time.LocalDateTime now) {
        java.time.LocalDateTime best = null;
        for (String r : reservations) {
            java.time.LocalDateTime t = parseReservation(r);
            if (t != null && t.isAfter(now) && (best == null || t.isBefore(best))) best = t;
        }
        return best;
    }
    /** 예약 문자열 → 일시 (형식이 틀리면 null) */
    public static java.time.LocalDateTime parseReservation(String r) {
        try {
            return java.time.LocalDateTime.parse(r.trim(), java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        } catch (Exception e) {
            return null;
        }
    }
    public int getTimeoutSec() { return timeoutSec; }
    public void setTimeoutSec(int timeoutSec) { this.timeoutSec = Math.max(0, timeoutSec); }
    public String getSuccessContains() { return successContains; }
    public void setSuccessContains(String s) { this.successContains = s == null ? "" : s; }
    public String getMemo() { return memo; }
    public void setMemo(String memo) { this.memo = memo == null ? "" : memo; }
    public String getLastRunAt() { return lastRunAt; }
    public void setLastRunAt(String lastRunAt) { this.lastRunAt = lastRunAt == null ? "" : lastRunAt; }
    public String getLastResult() { return lastResult; }
    public void setLastResult(String lastResult) { this.lastResult = lastResult == null ? "" : lastResult; }
    public String getLastJudgement() { return lastJudgement; }
    public void setLastJudgement(String s) { this.lastJudgement = s == null ? "" : s; }

    /** 깊은 복사 (편집 화면은 복사본을 고치다가 저장할 때만 원본에 반영) */
    public BatchJob copy() {
        BatchJob j = new BatchJob();
        j.id = id;
        j.description = description;
        j.group = group;
        j.enabled = enabled;
        j.scheduleEnabled = scheduleEnabled;
        j.method = method;
        j.url = url;
        j.params = KeyValue.copyList(params);
        j.headers = KeyValue.copyList(headers);
        j.body = body;
        j.bodyMode = bodyMode;
        j.bodyFields = KeyValue.copyList(bodyFields);
        j.cron = cron;
        j.setReservations(reservations);
        j.timeoutSec = timeoutSec;
        j.successContains = successContains;
        j.memo = memo;
        j.lastRunAt = lastRunAt;
        j.lastResult = lastResult;
        j.lastJudgement = lastJudgement;
        return j;
    }

    /** JSON 저장용 Map 으로 변환 (키 순서 유지) */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("description", description);
        m.put("group", group);
        m.put("enabled", enabled);
        m.put("scheduleEnabled", scheduleEnabled);
        m.put("method", method);
        m.put("url", url);
        m.put("params", KeyValue.toList(params));
        m.put("headers", KeyValue.toList(headers));
        m.put("body", body);
        m.put("bodyMode", bodyMode);
        m.put("bodyFields", KeyValue.toList(bodyFields));
        m.put("cron", cron);
        m.put("reservations", new ArrayList<Object>(reservations));
        m.put("timeoutSec", (long) timeoutSec);
        m.put("successContains", successContains);
        m.put("memo", memo);
        m.put("lastRunAt", lastRunAt);
        m.put("lastResult", lastResult);
        m.put("lastJudgement", lastJudgement);
        return m;
    }

    /** JSON Map → 객체. 없는 키는 기본값 (예전 버전 설정 파일도 읽을 수 있게) */
    public static BatchJob fromMap(Map<String, Object> m) {
        BatchJob j = new BatchJob();
        j.setId(Json.str(m, "id", ""));
        j.setDescription(Json.str(m, "description", ""));
        j.setGroup(Json.str(m, "group", ""));
        j.setEnabled(Json.bool(m, "enabled", true));
        j.setScheduleEnabled(Json.bool(m, "scheduleEnabled", false));
        j.setMethod(Json.str(m, "method", "GET"));
        j.setUrl(Json.str(m, "url", ""));
        j.setParams(KeyValue.fromList(m.get("params")));
        j.setHeaders(KeyValue.fromList(m.get("headers")));
        j.setBody(Json.str(m, "body", ""));
        j.setBodyMode(Json.str(m, "bodyMode", BODY_JSON));
        j.setBodyFields(KeyValue.fromList(m.get("bodyFields")));
        j.setCron(Json.str(m, "cron", ""));
        List<String> res = new ArrayList<>();
        for (Object o : Json.arr(m.get("reservations"))) if (o != null) res.add(o.toString());
        j.setReservations(res);
        j.setTimeoutSec(Json.integer(m, "timeoutSec", 0));
        j.setSuccessContains(Json.str(m, "successContains", ""));
        j.setMemo(Json.str(m, "memo", ""));
        j.setLastRunAt(Json.str(m, "lastRunAt", ""));
        j.setLastResult(Json.str(m, "lastResult", ""));
        j.setLastJudgement(Json.str(m, "lastJudgement", ""));
        return j;
    }

    @Override
    public String toString() {
        return id;
    }
}

package com.batchrunner.model;

import com.batchrunner.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 설정 파일(data/batch-config.json) 전체 내용.
 * <pre>
 * {
 *   "version": 1,
 *   "settings": { ...실행 옵션... },
 *   "variables": [ {"key":"baseUrl","value":"http://...","enabled":true} ],   ← 환경 변수
 *   "commonHeaders": [ {"key":"Authorization","value":"Bearer {{token}}"} ],  ← 모든 요청 공통 헤더
 *   "jobs": [ {...BatchJob...} ]                                               ← 목록 순서 = 실행 순서
 * }
 * </pre>
 * 이 파일만 복사하면 다른 PC 에서 같은 작업 구성을 그대로 쓸 수 있다.
 */
public class AppConfig {

    /** 실행 관련 전역 설정 ("설정" 탭) */
    public static class Settings {
        /** 순차 실행 시 작업 사이 대기 시간(ms) */
        public int delayBetweenMs = 1000;
        /** 실패하면 같은 묶음의 나머지 작업을 건너뛸지 */
        public boolean stopOnFailure = false;
        /** 실패 시 재시도 횟수 (0 = 재시도 안 함) */
        public int retryCount = 0;
        public int retryDelaySec = 5;
        /** 응답 대기 기본 타임아웃(초). 배치가 동기식으로 오래 돌면 넉넉히 */
        public int defaultTimeoutSec = 300;
        public int connectTimeoutSec = 10;
        /** HTTPS 인증서 검증 생략 (사내 자체서명 인증서) */
        public boolean ignoreSsl = false;
        /** QUARTZ: 요일 1=일..7=토 / SPRING: 0,7=일, 1=월..6=토 (6~7자리 크론에 적용) */
        public String dowMode = "QUARTZ";
        /** 복구 시 작업 하나당 최대 회차 */
        public int maxRunsPerJob = 500;
        /** 프로그램 시작 시 스케줄러 자동 시작 */
        public boolean schedulerAutoStart = false;
        /** 같은 작업이 이미 대기/실행 중이면 스케줄 회차를 건너뜀 */
        public boolean skipIfAlreadyQueued = true;

        // ---- 성공/실패 판정 (core.ResponseAnalyzer) ----
        /** 기본 성공 키워드. 영문 4자 이상은 앞부분 일치(COMPLETE → COMPLETED), 한글은 포함 여부 */
        public static final String DEFAULT_SUCCESS_KEYWORDS =
                "OK, SUCCESS, SUCCEED, COMPLETE, DONE, FINISH, STARTED, ACCEPTED, 성공, 완료, 정상";
        /** 기본 실패 키워드. 같은 단어가 양쪽에 걸리면 실패가 우선 (비정상, 미완료, INCOMPLETE) */
        public static final String DEFAULT_FAILURE_KEYWORDS =
                "FAIL, ERROR, EXCEPTION, ABORT, TIMEOUT, REJECT, DENIED, INCOMPLETE, UNSUCCESSFUL, NG, "
                        + "실패, 오류, 에러, 예외, 미완료, 미처리, 비정상";
        /** HTTP 2xx 응답의 본문을 분석해 성공/실패를 판정할지 (false 면 HTTP 코드만 봄) */
        public boolean analyzeBody = true;
        public String successKeywords = DEFAULT_SUCCESS_KEYWORDS;
        public String failureKeywords = DEFAULT_FAILURE_KEYWORDS;
        /** 본문으로 판단할 수 없을 때 실패로 볼지 (기본 false = HTTP 2xx 이면 성공) */
        public boolean unknownAsFailure = false;

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("delayBetweenMs", (long) delayBetweenMs);
            m.put("stopOnFailure", stopOnFailure);
            m.put("retryCount", (long) retryCount);
            m.put("retryDelaySec", (long) retryDelaySec);
            m.put("defaultTimeoutSec", (long) defaultTimeoutSec);
            m.put("connectTimeoutSec", (long) connectTimeoutSec);
            m.put("ignoreSsl", ignoreSsl);
            m.put("dowMode", dowMode);
            m.put("maxRunsPerJob", (long) maxRunsPerJob);
            m.put("schedulerAutoStart", schedulerAutoStart);
            m.put("skipIfAlreadyQueued", skipIfAlreadyQueued);
            m.put("analyzeBody", analyzeBody);
            m.put("successKeywords", successKeywords);
            m.put("failureKeywords", failureKeywords);
            m.put("unknownAsFailure", unknownAsFailure);
            return m;
        }

        static Settings fromMap(Map<String, Object> m) {
            Settings s = new Settings();
            if (m == null) return s;
            s.delayBetweenMs = Json.integer(m, "delayBetweenMs", s.delayBetweenMs);
            s.stopOnFailure = Json.bool(m, "stopOnFailure", s.stopOnFailure);
            s.retryCount = Json.integer(m, "retryCount", s.retryCount);
            s.retryDelaySec = Json.integer(m, "retryDelaySec", s.retryDelaySec);
            s.defaultTimeoutSec = Json.integer(m, "defaultTimeoutSec", s.defaultTimeoutSec);
            s.connectTimeoutSec = Json.integer(m, "connectTimeoutSec", s.connectTimeoutSec);
            s.ignoreSsl = Json.bool(m, "ignoreSsl", s.ignoreSsl);
            s.dowMode = Json.str(m, "dowMode", s.dowMode);
            s.maxRunsPerJob = Json.integer(m, "maxRunsPerJob", s.maxRunsPerJob);
            s.schedulerAutoStart = Json.bool(m, "schedulerAutoStart", s.schedulerAutoStart);
            s.skipIfAlreadyQueued = Json.bool(m, "skipIfAlreadyQueued", s.skipIfAlreadyQueued);
            s.analyzeBody = Json.bool(m, "analyzeBody", s.analyzeBody);
            s.successKeywords = Json.str(m, "successKeywords", s.successKeywords);
            s.failureKeywords = Json.str(m, "failureKeywords", s.failureKeywords);
            s.unknownAsFailure = Json.bool(m, "unknownAsFailure", s.unknownAsFailure);
            return s;
        }
    }

    private List<KeyValue> variables = new ArrayList<>();
    private List<KeyValue> commonHeaders = new ArrayList<>();
    /** 스케줄러 스레드가 동시에 읽으므로 CopyOnWriteArrayList */
    private final List<BatchJob> jobs = new java.util.concurrent.CopyOnWriteArrayList<>();
    private Settings settings = new Settings();

    public List<KeyValue> getVariables() { return variables; }
    public List<KeyValue> getCommonHeaders() { return commonHeaders; }
    public List<BatchJob> getJobs() { return jobs; }
    public Settings getSettings() { return settings; }

    /** 작업 ID 로 찾기 (대소문자 무시). 없으면 null */
    public BatchJob findJob(String id) {
        for (BatchJob j : jobs) if (j.getId().equalsIgnoreCase(id)) return j;
        return null;
    }

    /** 작업에 쓰인 그룹 이름 목록 (목록에 처음 나온 순서, 빈 값 제외) */
    public List<String> groupNames() {
        List<String> out = new ArrayList<>();
        for (BatchJob j : jobs) if (!j.getGroup().isEmpty() && !out.contains(j.getGroup())) out.add(j.getGroup());
        return out;
    }

    /** 그룹에 속한 작업 (목록 순서). group 이 "" 이면 그룹 없는 작업 */
    public List<BatchJob> jobsInGroup(String group) {
        List<BatchJob> out = new ArrayList<>();
        for (BatchJob j : jobs) if (j.getGroup().equalsIgnoreCase(group == null ? "" : group.trim())) out.add(j);
        return out;
    }

    /** 활성화된 변수 맵 */
    public Map<String, String> variableMap() {
        Map<String, String> m = new LinkedHashMap<>();
        for (KeyValue kv : variables) {
            if (kv.isEnabled() && !kv.getKey().trim().isEmpty()) m.put(kv.getKey().trim(), kv.getValue());
        }
        return m;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", 1L);
        m.put("settings", settings.toMap());
        m.put("variables", KeyValue.toList(variables));
        m.put("commonHeaders", KeyValue.toList(commonHeaders));
        List<Object> js = new ArrayList<>();
        for (BatchJob j : jobs) js.add(j.toMap());
        m.put("jobs", js);
        return m;
    }

    public static AppConfig fromMap(Map<String, Object> m) {
        AppConfig c = new AppConfig();
        if (m == null) return c;
        c.settings = Settings.fromMap(Json.obj(m.get("settings")));
        c.variables = KeyValue.fromList(m.get("variables"));
        c.commonHeaders = KeyValue.fromList(m.get("commonHeaders"));
        for (Object o : Json.arr(m.get("jobs"))) {
            Map<String, Object> jm = Json.obj(o);
            if (jm != null) c.jobs.add(BatchJob.fromMap(jm));
        }
        return c;
    }
}

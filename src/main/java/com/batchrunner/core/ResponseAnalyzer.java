package com.batchrunner.core;

import com.batchrunner.model.AppConfig;
import com.batchrunner.util.Json;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 응답 본문을 보고 배치가 "성공"했는지 "실패"했는지 판정한다.
 *
 * <p>배치 API 는 처리에 실패해도 HTTP 200 을 주고 본문에 {"result":"FAILED"} 처럼 알려주는 경우가 많다.
 * 그래서 HTTP 코드만으로는 부족하고, 본문의 상태 값을 읽어야 한다.
 * 이 클래스는 HTTP 2xx 응답에 대해서만 쓰인다 (2xx 가 아니면 본문과 관계없이 실패).
 *
 * <h3>판정 순서</h3>
 * <ol>
 *   <li><b>JSON 이면 필드를 본다</b> (최대 5단계 깊이의 객체, 배열은 루트가 배열일 때 첫 요소만)
 *     <ul>
 *       <li>강한 신호 ① 상태 필드: status, state, result, resultCode, code, success, isSuccess, exitStatus,
 *           …Status, …Yn, …Result 등. 값이 성공/실패 단어인지, Y/N, true/false 인지 본다.</li>
 *       <li>강한 신호 ② 오류 필드: error, errors, exception 에 값이 들어 있으면(빈 값/null 제외) 실패.</li>
 *       <li>약한 신호: message, msg, resultMsg, …Message 등의 문장에서 성공/실패 단어를 찾는다.
 *           강한 신호가 하나도 없을 때만 쓴다.</li>
 *       <li>같은 단계의 신호 중 실패가 하나라도 있으면 실패. (예: result=OK 인데 data.status=FAILED → 실패)
 *           "API 호출은 받았지만 배치는 실패" 같은 경우를 놓치지 않기 위해 보수적으로 판단한다.</li>
 *     </ul></li>
 *   <li><b>JSON 이 아니면 본문 전체에서 단어를 찾는다</b> (텍스트, XML 등).
 *       실패 단어만 있으면 실패, 성공 단어만 있으면 성공, 둘 다 있거나 둘 다 없으면 판단 불가.</li>
 *   <li>HTML 페이지는 화면 문구가 섞여 있어 판단하지 않는다 (판단 불가).</li>
 * </ol>
 *
 * <h3>단어 비교 규칙</h3>
 * <ul>
 *   <li>대소문자 무시. 본문은 영문자/숫자/한글 이외의 문자와 camelCase 경계에서 단어로 나눈다.</li>
 *   <li>영문 키워드가 4자 이상이면 앞부분 일치 (FAIL → FAILED, FAILURE / COMPLETE → COMPLETED).
 *       3자 이하(OK, NG)는 단어 전체 일치 (TOKEN 안의 OK 는 무시).</li>
 *   <li>한글 키워드는 포함 여부 (실패 → 실패했습니다).</li>
 *   <li>한 단어가 실패 키워드에 걸리면 그 단어로는 성공을 보지 않는다
 *       (비정상 ⊃ 정상, 미완료 ⊃ 완료, INCOMPLETE ⊃ COMPLETE 가 성공으로 잡히지 않게).</li>
 * </ul>
 * 키워드 목록은 설정 탭에서 바꿀 수 있다 ({@link AppConfig.Settings#successKeywords}, {@link AppConfig.Settings#failureKeywords}).
 */
public final class ResponseAnalyzer {

    /** 판정 결과 */
    public enum Verdict { SUCCESS, FAILED, UNKNOWN }

    /** 판정 + 근거 (화면의 "판정 내용" 열과 로그에 표시) */
    public static final class Analysis {
        public final Verdict verdict;
        /** 예: "result=FAILED", "본문에 'COMPLETED'", "JSON 에 성공/실패 표시 없음" */
        public final String reason;

        Analysis(Verdict verdict, String reason) {
            this.verdict = verdict;
            this.reason = reason;
        }

        @Override public String toString() { return verdict + " (" + reason + ")"; }
    }

    /** JSON 상태 필드 이름 (소문자, _ - 제거 후 비교). 이름이 …status / …yn / …result / …state 로 끝나도 상태 필드로 본다. */
    private static final Set<String> STATUS_KEYS = set(
            "status", "state", "result", "resultcode", "resultcd", "resultstatus", "code",
            "returncode", "rtncode", "rtncd", "retcode", "success", "issuccess", "succeeded", "ok",
            "outcome", "exitstatus", "exitcode", "batchstatus", "jobstatus");
    /** 값이 들어 있으면 그 자체로 실패인 필드 */
    private static final Set<String> ERROR_KEYS = set("error", "errors", "exception", "exceptions");
    /** 문장 형태의 메시지 필드 (약한 신호). …msg / …message 로 끝나도 해당 */
    private static final Set<String> MESSAGE_KEYS = set(
            "message", "msg", "resultmsg", "resultmessage", "rtnmsg", "retmsg", "returnmsg", "returnmessage",
            "errmsg", "errormsg", "errormessage", "description", "detail");
    /** 오류 필드에 이 값만 있으면 "오류 없음"으로 본다 */
    private static final Set<String> EMPTY_ERROR_VALUES = set("", "null", "none", "0", "false", "n", "no");

    private static final int MAX_DEPTH = 5;
    private static final int MAX_TEXT_SCAN = 20000;

    private final List<String> successWords;
    private final List<String> failureWords;

    /**
     * @param successCsv 성공 키워드 (쉼표 구분). 예: "OK,SUCCESS,COMPLETE,성공,완료"
     * @param failureCsv 실패 키워드 (쉼표 구분). 예: "FAIL,ERROR,EXCEPTION,실패,오류"
     */
    public ResponseAnalyzer(String successCsv, String failureCsv) {
        this.successWords = words(successCsv);
        this.failureWords = words(failureCsv);
    }

    /** 설정 탭의 키워드로 만든다 */
    public static ResponseAnalyzer of(AppConfig.Settings st) {
        return new ResponseAnalyzer(st.successKeywords, st.failureKeywords);
    }

    /** 본문 판정. 예외를 던지지 않는다. */
    public Analysis analyze(String body) {
        if (body == null || body.trim().isEmpty()) return new Analysis(Verdict.UNKNOWN, "응답 본문 없음");
        String t = body.trim();
        if (t.charAt(0) == '{' || t.charAt(0) == '[') {
            try {
                return analyzeJson(Json.parse(t));
            } catch (IllegalArgumentException notJson) {
                // JSON 처럼 생겼지만 문법이 틀림 → 텍스트로 판단
            }
        }
        String head = t.substring(0, Math.min(t.length(), 200)).toLowerCase(Locale.ROOT);
        if (head.startsWith("<!doctype html") || head.startsWith("<html") || head.contains("<html")) {
            return new Analysis(Verdict.UNKNOWN, "HTML 응답 (본문 판단 안 함)");
        }
        return analyzeText(t);
    }

    // ------------------------------------------------------------------ JSON

    /** JSON 필드 하나에서 얻은 판정 신호 */
    private static final class Signal {
        final Verdict verdict;
        final String path;
        final String shown;

        Signal(Verdict verdict, String path, Object value) {
            this.verdict = verdict;
            this.path = path;
            String s = value instanceof Map ? "{…}" : value instanceof List ? "[…]" : String.valueOf(value);
            s = s.replaceAll("\\s+", " ").trim();
            this.shown = s.length() > 40 ? s.substring(0, 40) + "…" : s;
        }
    }

    private Analysis analyzeJson(Object root) {
        Object start = root;
        if (root instanceof List) {
            List<?> l = (List<?>) root;
            start = l.isEmpty() ? null : l.get(0);
        }
        List<Signal> strong = new ArrayList<>();
        List<Signal> weak = new ArrayList<>();
        walk(start, "", 0, strong, weak);

        Signal s = pick(strong);
        if (s == null) s = pick(weak);
        if (s == null) return new Analysis(Verdict.UNKNOWN, "JSON 에 성공/실패 표시 없음");
        return new Analysis(s.verdict, s.path + "=" + s.shown);
    }

    /** 실패 신호가 하나라도 있으면 그것, 없으면 첫 성공 신호 */
    private static Signal pick(List<Signal> signals) {
        for (Signal s : signals) if (s.verdict == Verdict.FAILED) return s;
        for (Signal s : signals) if (s.verdict == Verdict.SUCCESS) return s;
        return null;
    }

    @SuppressWarnings("unchecked")
    private void walk(Object node, String path, int depth, List<Signal> strong, List<Signal> weak) {
        if (!(node instanceof Map) || depth >= MAX_DEPTH) return;
        for (Map.Entry<String, Object> e : ((Map<String, Object>) node).entrySet()) {
            String key = e.getKey();
            Object v = e.getValue();
            String norm = key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
            String p = path.isEmpty() ? key : path + "." + key;

            if (ERROR_KEYS.contains(norm)) {
                if (hasErrorValue(v)) strong.add(new Signal(Verdict.FAILED, p, v));
                if (v instanceof Map) walk(v, p, depth + 1, strong, weak);
                continue;
            }
            if (v instanceof Map) {           // 하위 객체: 예) {"data":{"status":"FAILED"}}
                walk(v, p, depth + 1, strong, weak);
                continue;
            }
            if (v instanceof List) continue;  // 목록 안의 상태(이력 등)는 오판 위험이 커서 보지 않는다

            if (isStatusKey(norm)) {
                Verdict vd = classifyStatusValue(v);
                if (vd != null) strong.add(new Signal(vd, p, v));
            } else if (isMessageKey(norm) && v instanceof String) {
                Verdict vd = classifyText((String) v);
                if (vd != null) weak.add(new Signal(vd, p, v));
            }
        }
    }

    private static boolean isStatusKey(String norm) {
        return STATUS_KEYS.contains(norm) || norm.endsWith("status") || norm.endsWith("yn")
                || norm.endsWith("result") || norm.endsWith("state");
    }

    private static boolean isMessageKey(String norm) {
        return MESSAGE_KEYS.contains(norm) || norm.endsWith("msg") || norm.endsWith("message");
    }

    /** error/errors/exception 필드에 실제 내용이 있는지 */
    private static boolean hasErrorValue(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Map) return !((Map<?, ?>) v).isEmpty();
        if (v instanceof List) return !((List<?>) v).isEmpty();
        if (v instanceof Number) return ((Number) v).doubleValue() != 0;
        return !EMPTY_ERROR_VALUES.contains(String.valueOf(v).trim().toLowerCase(Locale.ROOT));
    }

    /** 상태 필드 값 판정. 숫자 코드(0000, 200 등)는 의미가 API 마다 달라 판단하지 않는다(null). */
    private Verdict classifyStatusValue(Object v) {
        if (v instanceof Boolean) return (Boolean) v ? Verdict.SUCCESS : Verdict.FAILED;
        if (!(v instanceof String)) return null;
        String u = ((String) v).trim().toUpperCase(Locale.ROOT);
        if (u.equals("Y") || u.equals("YES") || u.equals("TRUE") || u.equals("T")) return Verdict.SUCCESS;
        if (u.equals("N") || u.equals("NO") || u.equals("FALSE") || u.equals("F")) return Verdict.FAILED;
        return classifyText((String) v);
    }

    /** 짧은 문장/값 하나 판정. 실패 단어가 있으면 실패 우선. 단어가 없으면 null. */
    private Verdict classifyText(String s) {
        Found f = scan(s);
        if (f.failure != null) return Verdict.FAILED;
        if (f.success != null) return Verdict.SUCCESS;
        return null;
    }

    // ------------------------------------------------------------------ 텍스트

    private Analysis analyzeText(String t) {
        Found f = scan(t.length() > MAX_TEXT_SCAN ? t.substring(0, MAX_TEXT_SCAN) : t);
        if (f.failure != null && f.success == null) return new Analysis(Verdict.FAILED, "본문에 '" + f.failure + "'");
        if (f.success != null && f.failure == null) return new Analysis(Verdict.SUCCESS, "본문에 '" + f.success + "'");
        if (f.success != null) {
            return new Analysis(Verdict.UNKNOWN, "본문에 성공('" + f.success + "')·실패('" + f.failure + "') 단어가 모두 있음");
        }
        return new Analysis(Verdict.UNKNOWN, "본문에 성공/실패 단어 없음");
    }

    /** 처음 발견한 성공 단어, 실패 단어 (원문 표기) */
    private static final class Found {
        String success;
        String failure;
    }

    private Found scan(String text) {
        Found f = new Found();
        // camelCase 경계 분리 (jobFailed → job Failed), 그 외 기호/공백/숫자 경계로 단어 분리
        String spaced = text.replaceAll("([a-z])([A-Z])", "$1 $2");
        for (String raw : spaced.split("[^\\p{L}\\p{N}]+")) {
            if (raw.isEmpty()) continue;
            String tok = raw.toUpperCase(Locale.ROOT);
            if (matchesAny(tok, failureWords)) {
                if (f.failure == null) f.failure = raw;
            } else if (matchesAny(tok, successWords)) {
                if (f.success == null) f.success = raw;
            }
            if (f.failure != null && f.success != null) break;
        }
        return f;
    }

    private static boolean matchesAny(String token, List<String> keywords) {
        for (String kw : keywords) {
            if (!isAscii(kw)) {
                if (token.contains(kw)) return true;
            } else if (kw.length() >= 4 ? token.startsWith(kw) : token.equals(kw)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ helpers

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 127) return false;
        return true;
    }

    /** "OK, Success ,완료" → [OK, SUCCESS, 완료] (중복·빈 값 제거) */
    private static List<String> words(String csv) {
        Set<String> out = new LinkedHashSet<>();
        if (csv != null) {
            for (String w : csv.split("[,\\s]+")) {
                String t = w.trim().toUpperCase(Locale.ROOT);
                if (!t.isEmpty()) out.add(t);
            }
        }
        return new ArrayList<>(out);
    }

    private static Set<String> set(String... s) {
        return new HashSet<>(Arrays.asList(s));
    }
}

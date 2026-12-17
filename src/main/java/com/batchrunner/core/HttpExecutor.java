package com.batchrunner.core;

import com.batchrunner.model.AppConfig;
import com.batchrunner.model.BatchJob;
import com.batchrunner.model.KeyValue;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 배치 작업 정의(BatchJob)를 실제 HTTP 요청으로 변환해 호출한다.
 *
 * <h3>왜 java.net.http.HttpClient 가 아니라 HttpURLConnection 인가</h3>
 * Windows 용 JDK 의 HttpClient 는 내부적으로 NIO Selector 를 쓰고, Selector 는 내부 파이프에
 * AF_UNIX(유닉스 도메인) 소켓을 사용한다. 보안 솔루션이 설치된 사내 PC/VDI 에서는 이 소켓이 막혀
 * "Unable to establish loopback connection" 오류로 모든 호출이 실패하는 경우가 실제로 확인되었다.
 * HttpURLConnection 은 일반 블로킹 소켓만 사용하므로 이런 환경에서도 동작한다.
 *
 * <h3>요청 조립 순서</h3>
 * <ol>
 *   <li>URL 의 {{변수}} 치환</li>
 *   <li>파라미터 탭(쿼리스트링) 값을 치환 + URL 인코딩 후 URL 뒤에 붙임</li>
 *   <li>공통 헤더 → 작업 헤더 순으로 적용 (이름이 같으면 작업 헤더가 우선, 대소문자 무시)</li>
 *   <li>본문 치환. Content-Type 이 없으면 JSON 모양이면 application/json, 아니면 text/plain 자동 지정</li>
 * </ol>
 */
public final class HttpExecutor {

    /** 응답 본문은 최대 1MB 까지만 보관 (로그/화면 표시용) */
    private static final int MAX_BODY = 1024 * 1024;

    /** HttpURLConnection 이 직접 관리하므로 사용자가 지정해도 무시하는 헤더 */
    private static final Set<String> RESTRICTED = new java.util.HashSet<>(Arrays.asList(
            "connection", "content-length", "host", "transfer-encoding"));

    private HttpExecutor() { }

    /** 실제로 보낼 요청 내용. 미리보기 화면과 실제 실행이 같은 조립 로직을 쓰도록 분리했다. */
    public static class PreparedRequest {
        public String method;
        public String url;
        /** 순서 유지 (화면/로그 표시용) */
        public Map<String, String> headers = new LinkedHashMap<>();
        public String body = "";
        /** 값을 찾지 못한 {{변수}} 이름들. 비어 있지 않으면 실제 실행은 하지 않는다. */
        public Set<String> unresolved;
        public List<String> warnings = new ArrayList<>();
        /** 본문 그리드의 잘못된 값 (숫자 타입에 글자 등). 비어 있지 않으면 실제 실행은 하지 않는다. */
        public List<String> errors = new ArrayList<>();

        /** 사람이 읽을 수 있는 HTTP 요청 형태 문자열 */
        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append(method).append(' ').append(url).append('\n');
            for (Map.Entry<String, String> e : headers.entrySet()) {
                sb.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
            }
            if (!body.isEmpty()) sb.append('\n').append(body).append('\n');
            if (!unresolved.isEmpty()) sb.append("\n※ 해석되지 않은 변수: ").append(unresolved).append('\n');
            for (String e : errors) sb.append("※ 본문 오류: ").append(e).append('\n');
            for (String w : warnings) sb.append("※ ").append(w).append('\n');
            return sb.toString();
        }
    }

    /**
     * 작업 정의 + 환경 변수 + 기준 시각으로 실제 요청을 조립한다 (네트워크 호출 없음).
     *
     * @param baseTime {{date}} 계열 변수의 기준 시각. 복구/스케줄 실행이면 원래 예정 시각.
     */
    public static PreparedRequest prepare(BatchJob job, AppConfig cfg, LocalDateTime baseTime) {
        VariableResolver r = new VariableResolver(cfg.variableMap(), baseTime);
        PreparedRequest p = new PreparedRequest();
        p.method = job.getMethod();

        // 1) URL + 쿼리스트링. 사용자가 URL 에 직접 ?a=b 를 적었으면 & 로 이어 붙인다.
        String url = r.resolve(job.getUrl());
        StringBuilder query = new StringBuilder();
        for (KeyValue kv : job.getParams()) {
            if (!kv.isEnabled() || kv.getKey().trim().isEmpty()) continue;
            if (query.length() > 0) query.append('&');
            query.append(encode(r.resolve(kv.getKey().trim()))).append('=').append(encode(r.resolve(kv.getValue())));
        }
        if (query.length() > 0) url = url + (url.contains("?") ? "&" : "?") + query;
        p.url = url;

        // 2) 헤더: 공통 헤더 → 작업 헤더 순. lower 맵으로 대소문자 무시 중복을 찾아 앞의 것을 지운다.
        Map<String, String> lower = new LinkedHashMap<>();
        for (List<KeyValue> src : Arrays.asList(cfg.getCommonHeaders(), job.getHeaders())) {
            for (KeyValue kv : src) {
                if (!kv.isEnabled() || kv.getKey().trim().isEmpty()) continue;
                String name = kv.getKey().trim();
                String existing = lower.get(name.toLowerCase(Locale.ROOT));
                if (existing != null) p.headers.remove(existing);
                lower.put(name.toLowerCase(Locale.ROOT), name);
                p.headers.put(name, r.resolve(kv.getValue()));
            }
        }

        // 3) 본문 + Content-Type 자동 지정
        //    그리드 방식이면 줄마다 변수 치환 → 타입 변환 → JSON 객체로 조립 (값 안의 따옴표 등도 올바르게 이스케이프됨)
        if (job.isGridBody()) {
            p.body = BodyGrid.build(job.getBodyFields(), r::resolve, p.errors);
        } else {
            p.body = r.resolve(job.getBody() == null ? "" : job.getBody());
        }
        if (!p.body.trim().isEmpty() && !lower.containsKey("content-type")) {
            String t = p.body.trim();
            p.headers.put("Content-Type", (t.startsWith("{") || t.startsWith("["))
                    ? "application/json; charset=UTF-8" : "text/plain; charset=UTF-8");
        }
        if ((p.method.equals("GET") || p.method.equals("DELETE")) && !p.body.trim().isEmpty()) {
            p.warnings.add(p.method + " 요청의 본문은 전송되지 않습니다. 값은 파라미터 탭(쿼리스트링)에 넣으세요.");
        }
        p.unresolved = r.getUnresolved();
        return p;
    }

    /** {@link #execute(BatchJob, AppConfig, LocalDateTime, Consumer)} 의 중지 콜백 없는 버전 */
    public static ExecutionResult execute(BatchJob job, AppConfig cfg, LocalDateTime baseTime) {
        return execute(job, cfg, baseTime, null);
    }

    /**
     * 실제 HTTP 호출.
     *
     * @param onConnection 연결 객체를 받는 콜백. 호출 측(BatchRunner)은 이 객체를 보관했다가
     *                     사용자가 "중지"를 누르면 disconnect() 로 소켓을 끊어 블로킹 읽기를 즉시 깨운다.
     * @return 성공/실패, 상태코드, 소요시간, 요청/응답 원문. 예외를 던지지 않는다.
     */
    public static ExecutionResult execute(BatchJob job, AppConfig cfg, LocalDateTime baseTime,
                                          Consumer<HttpURLConnection> onConnection) {
        ExecutionResult res = new ExecutionResult();
        long start = System.nanoTime();
        HttpURLConnection conn = null;
        try {
            PreparedRequest p = prepare(job, cfg, baseTime);
            res.requestLine = p.method + " " + p.url;
            StringBuilder rh = new StringBuilder();
            for (Map.Entry<String, String> e : p.headers.entrySet()) rh.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
            res.requestHeaders = rh.toString();
            res.requestBody = p.body;

            // 사전 검증: 변수 누락/잘못된 URL 은 서버에 보내지 않고 바로 실패 처리
            if (!p.unresolved.isEmpty()) {
                throw new IllegalStateException("해석되지 않은 변수가 있습니다: " + p.unresolved + " (환경 변수 탭 확인)");
            }
            if (!p.errors.isEmpty()) {
                throw new IllegalStateException("본문(그리드) 값 오류: " + String.join(" / ", p.errors));
            }
            String lowerUrl = p.url.toLowerCase(Locale.ROOT);
            if (!lowerUrl.startsWith("http://") && !lowerUrl.startsWith("https://")) {
                throw new IllegalStateException("URL은 http:// 또는 https:// 로 시작해야 합니다: " + p.url);
            }

            AppConfig.Settings st = cfg.getSettings();
            int timeoutSec = job.getTimeoutSec() > 0 ? job.getTimeoutSec() : st.defaultTimeoutSec;

            conn = (HttpURLConnection) new URL(p.url).openConnection();
            if (onConnection != null) onConnection.accept(conn);
            conn.setConnectTimeout(Math.max(1, st.connectTimeoutSec) * 1000);
            conn.setReadTimeout(Math.max(1, timeoutSec) * 1000);   // 배치가 응답을 늦게 주면 이 시간까지 대기
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(true);
            if (st.ignoreSsl && conn instanceof HttpsURLConnection) {
                // 사내 자체서명 인증서 대응: 이 연결에만 "모든 인증서 신뢰 + 호스트명 검증 생략" 적용
                HttpsURLConnection https = (HttpsURLConnection) conn;
                https.setSSLSocketFactory(trustAllFactory());
                https.setHostnameVerifier((host, session) -> true);
            }
            setMethod(conn, p.method, res);

            for (Map.Entry<String, String> e : p.headers.entrySet()) {
                if (RESTRICTED.contains(e.getKey().toLowerCase(Locale.ROOT))) continue;
                conn.setRequestProperty(e.getKey(), e.getValue());
            }

            // 본문 전송 (GET/DELETE 는 HttpURLConnection 특성상 본문을 보내면 POST 로 바뀌므로 제외)
            boolean sendBody = !p.body.isEmpty() && !p.method.equals("GET") && !p.method.equals("DELETE");
            if (sendBody) {
                byte[] bytes = p.body.getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                }
            }

            // 응답 읽기. 4xx/5xx 는 getInputStream 이 예외를 던지므로 getErrorStream 으로 본문을 읽는다.
            res.statusCode = conn.getResponseCode();
            res.responseHeaders = headersToString(conn.getHeaderFields());
            InputStream in = res.statusCode >= 400 ? conn.getErrorStream() : conn.getInputStream();
            byte[] bytes = readLimited(in);
            Charset cs = charsetOf(conn.getContentType());
            String body = new String(bytes, 0, Math.min(bytes.length, MAX_BODY), cs);
            if (bytes.length > MAX_BODY) body += "\n…(응답이 1MB를 넘어 잘렸습니다)";
            res.responseBody = body;

            judge(res, job, st);
        } catch (SocketTimeoutException e) {
            res.error = "타임아웃: " + e.getMessage();
        } catch (java.net.ConnectException e) {
            res.error = "연결 실패: " + (e.getMessage() == null ? "서버에 연결할 수 없습니다" : e.getMessage());
        } catch (java.net.UnknownHostException e) {
            res.error = "호스트를 찾을 수 없음: " + e.getMessage();
        } catch (java.net.SocketException e) {
            // 중지 버튼으로 disconnect() 하면 여기로 온다
            res.error = Thread.currentThread().isInterrupted() ? "중지됨" : "소켓 오류: " + e.getMessage();
        } catch (Exception e) {
            res.error = e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            if (conn != null) conn.disconnect();
        }
        if (res.judgement.isEmpty()) res.judgement = res.error;   // 연결 실패·타임아웃 등은 오류 내용이 곧 판정 내용
        res.elapsedMs = (System.nanoTime() - start) / 1_000_000;
        return res;
    }

    /**
     * 응답을 받은 뒤 성공/실패 판정. res.success, res.error, res.judgement 를 채운다.
     *
     * <ol>
     *   <li>HTTP 2xx 가 아니면 실패 (본문은 보지 않음)</li>
     *   <li>작업에 "성공 판단 문자열"을 지정했다면 그 문자열 포함 여부로만 판정 (본문 분석보다 우선)</li>
     *   <li>설정에서 본문 분석을 켰다면 {@link ResponseAnalyzer} 로 판정.
     *       실패 → 실패 / 성공 → 성공 / 판단 불가 → 설정에 따라 성공(기본) 또는 실패</li>
     *   <li>본문 분석을 껐다면 HTTP 2xx 만으로 성공</li>
     * </ol>
     */
    static void judge(ExecutionResult res, BatchJob job, AppConfig.Settings st) {
        String http = "HTTP " + res.statusCode;
        if (res.statusCode < 200 || res.statusCode >= 300) {
            res.success = false;
            res.error = http;
            res.judgement = http + " · 실패 (2xx 아님)";
            return;
        }
        String must = job.getSuccessContains();
        if (!must.isEmpty()) {
            res.success = res.responseBody.contains(must);
            if (res.success) {
                res.judgement = http + " · 성공 판정: 성공 문자열 '" + must + "' 포함";
            } else {
                res.error = "응답에 성공 문자열 '" + must + "' 이(가) 없습니다.";
                res.judgement = http + " · 실패 판정: 성공 문자열 '" + must + "' 없음";
            }
            return;
        }
        if (!st.analyzeBody) {
            res.success = true;
            res.judgement = http + " · 성공 (본문 분석 꺼짐)";
            return;
        }
        ResponseAnalyzer.Analysis a = ResponseAnalyzer.of(st).analyze(res.responseBody);
        switch (a.verdict) {
            case FAILED:
                res.success = false;
                res.error = "응답 본문이 실패를 나타냅니다: " + a.reason;
                res.judgement = http + " · 실패 판정: " + a.reason;
                break;
            case SUCCESS:
                res.success = true;
                res.judgement = http + " · 성공 판정: " + a.reason;
                break;
            default:
                if (st.unknownAsFailure) {
                    res.success = false;
                    res.error = "응답 본문으로 성공 여부를 판단할 수 없습니다: " + a.reason;
                    res.judgement = http + " · 판단 불가 → 실패 처리 (" + a.reason + ")";
                } else {
                    res.success = true;
                    res.judgement = http + " · 성공 (" + a.reason + ", HTTP 코드 기준)";
                }
        }
    }

    /**
     * HttpURLConnection 은 PATCH 를 지원하지 않는다.
     * PATCH 는 POST + X-HTTP-Method-Override: PATCH 로 보낸다 (Spring HiddenHttpMethodFilter 등에서 인식).
     */
    private static void setMethod(HttpURLConnection conn, String method, ExecutionResult res) throws ProtocolException {
        try {
            conn.setRequestMethod(method);
        } catch (ProtocolException e) {
            conn.setRequestMethod("POST");
            conn.setRequestProperty("X-HTTP-Method-Override", method);
            res.requestLine += "   (※ " + method + " 미지원 → POST + X-HTTP-Method-Override 로 전송)";
        }
    }

    /** 응답 스트림을 최대 MAX_BODY+1 바이트까지 읽는다 (그 이상은 버림) */
    private static byte[] readLimited(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        try (InputStream is = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                if (bos.size() <= MAX_BODY) bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    /** 쿼리스트링 값 인코딩. 공백은 + 대신 %20 */
    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            return s;
        }
    }

    private static String headersToString(Map<String, List<String>> h) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<String>> e : h.entrySet()) {
            if (e.getKey() == null) {           // 상태줄 (HTTP/1.1 200 OK)
                sb.insert(0, String.join(", ", e.getValue()) + "\n");
                continue;
            }
            sb.append(e.getKey()).append(": ").append(String.join(", ", e.getValue())).append('\n');
        }
        return sb.toString();
    }

    private static final Pattern CHARSET = Pattern.compile("charset=\"?([\\w\\-]+)", Pattern.CASE_INSENSITIVE);

    /** Content-Type 헤더의 charset (없으면 UTF-8). EUC-KR 등 사내 레거시 서버 응답 대응 */
    private static Charset charsetOf(String contentType) {
        if (contentType != null) {
            Matcher m = CHARSET.matcher(contentType);
            if (m.find()) {
                try { return Charset.forName(m.group(1)); } catch (Exception ignored) { }
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static SSLSocketFactory trustAll;

    /** 인증서 검증을 하지 않는 SSL 소켓 팩토리 (설정에서 'SSL 검증 무시'를 켠 경우에만 사용) */
    private static synchronized SSLSocketFactory trustAllFactory() throws Exception {
        if (trustAll == null) {
            TrustManager[] tm = {new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) { }
                public void checkServerTrusted(X509Certificate[] c, String a) { }
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }};
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tm, new SecureRandom());
            trustAll = ctx.getSocketFactory();
        }
        return trustAll;
    }
}

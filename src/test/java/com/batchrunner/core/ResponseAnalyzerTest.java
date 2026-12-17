package com.batchrunner.core;

import com.batchrunner.model.AppConfig;
import com.batchrunner.model.BatchJob;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 응답 본문 성공/실패 판정 ({@link ResponseAnalyzer}) 과 HttpExecutor 연결 테스트 */
class ResponseAnalyzerTest {

    private final ResponseAnalyzer a = new ResponseAnalyzer(
            AppConfig.Settings.DEFAULT_SUCCESS_KEYWORDS, AppConfig.Settings.DEFAULT_FAILURE_KEYWORDS);

    private ResponseAnalyzer.Verdict v(String body) {
        return a.analyze(body).verdict;
    }

    private static final ResponseAnalyzer.Verdict OK = ResponseAnalyzer.Verdict.SUCCESS;
    private static final ResponseAnalyzer.Verdict FAIL = ResponseAnalyzer.Verdict.FAILED;
    private static final ResponseAnalyzer.Verdict UNKNOWN = ResponseAnalyzer.Verdict.UNKNOWN;

    @Test
    void jsonStatusFields() {
        assertEquals(OK, v("{\"status\":\"SUCCESS\"}"));
        assertEquals(OK, v("{\"result\":\"ok\"}"));
        assertEquals(OK, v("{\"exitStatus\":\"COMPLETED\",\"jobId\":12}"));          // Spring Batch
        assertEquals(FAIL, v("{\"result\":\"FAILED\"}"));
        assertEquals(FAIL, v("{\"batchStatus\":\"ABORTED\"}"));
        assertEquals(FAIL, v("{\"status\":\"INCOMPLETE\"}"));                         // COMPLETE 로 오인 금지
        assertEquals("result=FAILED", a.analyze("{\"result\":\"FAILED\"}").reason);
    }

    @Test
    void booleanAndYnFields() {
        assertEquals(OK, v("{\"success\":true}"));
        assertEquals(FAIL, v("{\"success\":false,\"data\":null}"));
        assertEquals(OK, v("{\"resultYn\":\"Y\"}"));
        assertEquals(FAIL, v("{\"successYn\":\"N\"}"));
    }

    @Test
    void failureWinsAndNestedFields() {
        // API 는 받았지만(result=OK) 배치는 실패(data.status=FAILED) → 실패
        ResponseAnalyzer.Analysis r = a.analyze("{\"result\":\"OK\",\"data\":{\"status\":\"FAILED\"}}");
        assertEquals(FAIL, r.verdict);
        assertEquals("data.status=FAILED", r.reason);
        // 목록 안의 과거 이력 상태는 보지 않는다
        assertEquals(OK, v("{\"status\":\"OK\",\"history\":[{\"status\":\"FAILED\"}]}"));
    }

    @Test
    void errorFields() {
        assertEquals(FAIL, v("{\"error\":\"connection refused\"}"));
        assertEquals(FAIL, v("{\"errors\":[{\"field\":\"date\"}]}"));
        assertEquals(OK, v("{\"error\":null,\"status\":\"OK\"}"));
        assertEquals(OK, v("{\"error\":\"\",\"errors\":[],\"result\":\"SUCCESS\"}"));
    }

    @Test
    void messageFieldsOnlyWhenNoStatus() {
        // 숫자 코드(0000)는 의미를 모르므로 message 로 판단
        assertEquals(OK, v("{\"code\":\"0000\",\"message\":\"배치가 정상 처리되었습니다\"}"));
        assertEquals(FAIL, v("{\"code\":\"9999\",\"msg\":\"처리 중 오류가 발생했습니다\"}"));
        assertEquals(FAIL, v("{\"resultMsg\":\"비정상 종료\"}"));                      // 정상 ⊂ 비정상
        assertEquals(UNKNOWN, v("{\"code\":200,\"data\":{\"count\":3}}"));
    }

    @Test
    void plainTextAndXml() {
        assertEquals(OK, v("OK"));
        assertEquals(OK, v("Batch job completed successfully"));
        assertEquals(FAIL, v("FAILED: input file not found"));
        assertEquals(FAIL, v("배치 실패"));
        assertEquals(FAIL, v("미완료"));
        assertEquals(OK, v("<response><result>SUCCESS</result></response>"));
        assertEquals(UNKNOWN, v("SUCCESS 10, ERROR 2"));                              // 둘 다 → 판단 불가
        assertEquals(OK, v("request accepted, PASSWORD changed"));                    // PASSWORD 는 실패/성공 단어 아님
    }

    @Test
    void wordRules() {
        assertEquals(UNKNOWN, v("TOKEN BROKEN"));        // TOKEN 안의 OK 는 단어가 아님
        assertEquals(FAIL, v("jobFailed"));              // camelCase 분리
        assertEquals(FAIL, v("ERRORS=1"));               // ERROR 앞부분 일치
        assertEquals(UNKNOWN, v(""));
        assertEquals(UNKNOWN, v("<!DOCTYPE html><html><body>Login failed</body></html>"));   // HTML 은 판단 안 함
    }

    // ------------------------------------------------------------------ HttpExecutor 연결

    /** 요청 1건에 정해진 응답을 주는 아주 작은 HTTP 서버 (블로킹 소켓) */
    private static String serveOnce(int status, String body) throws Exception {
        ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try (ServerSocket s = ss; Socket c = s.accept()) {
                InputStream in = c.getInputStream();
                byte[] buf = new byte[8192];
                int n = in.read(buf);   // 요청 헤더 (GET 이라 본문 없음)
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                OutputStream out = c.getOutputStream();
                out.write(("HTTP/1.1 " + status + " X\r\nContent-Type: application/json; charset=UTF-8\r\n"
                        + "Content-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(b);
                out.flush();
            } catch (Exception ignored) {
            }
        });
        t.setDaemon(true);
        t.start();
        return "http://127.0.0.1:" + ss.getLocalPort() + "/batch";
    }

    private static ExecutionResult call(int status, String body, AppConfig cfg) throws Exception {
        BatchJob job = new BatchJob();
        job.setId("T");
        job.setUrl(serveOnce(status, body));
        return HttpExecutor.execute(job, cfg, LocalDateTime.now());
    }

    @Test
    void http200WithFailedBodyIsFailure() throws Exception {
        ExecutionResult r = call(200, "{\"result\":\"FAILED\",\"message\":\"no data\"}", new AppConfig());
        assertFalse(r.success);
        assertEquals(200, r.statusCode);
        assertEquals("HTTP 200 · 실패 판정: result=FAILED", r.judgement);
    }

    @Test
    void http200WithSuccessBody() throws Exception {
        ExecutionResult r = call(200, "{\"status\":\"COMPLETED\"}", new AppConfig());
        assertTrue(r.success);
        assertEquals("HTTP 200 · 성공 판정: status=COMPLETED", r.judgement);
    }

    @Test
    void unknownBodyFollowsSetting() throws Exception {
        AppConfig cfg = new AppConfig();
        ExecutionResult r = call(200, "{\"count\":3}", cfg);
        assertTrue(r.success);                                     // 기본: HTTP 2xx 기준 성공
        assertTrue(r.judgement.contains("HTTP 코드 기준"));
        cfg.getSettings().unknownAsFailure = true;
        assertFalse(call(200, "{\"count\":3}", cfg).success);     // 판단 불가 → 실패 처리
        cfg.getSettings().analyzeBody = false;
        assertTrue(call(200, "{\"result\":\"FAILED\"}", cfg).success);   // 본문 분석 끔 → HTTP 만
    }

    @Test
    void non2xxIsFailureRegardlessOfBody() throws Exception {
        ExecutionResult r = call(500, "{\"status\":\"SUCCESS\"}", new AppConfig());
        assertFalse(r.success);
        assertEquals("HTTP 500 · 실패 (2xx 아님)", r.judgement);
    }
}

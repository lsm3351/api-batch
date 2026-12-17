package com.batchrunner.importer;

import com.batchrunner.model.BatchJob;
import com.batchrunner.model.KeyValue;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** IntelliJ HTTP Client 형식(.http) 가져오기 테스트 */
class HttpFileParserTest {

    private static final String FILE = String.join("\n",
            "@baseUrl = http://10.0.0.1:8080",
            "@token = abc123",
            "",
            "### 모바일 캠페인 연동",
            "# @name MOB0002_DA_WMS_CMPN_IF",
            "# @timeout 10 m",
            "POST {{baseUrl}}/batch/run?fromDate={{date-1d:yyyyMMdd}}&mode=full HTTP/1.1",
            "Content-Type: application/json",
            "Authorization: Bearer {{token}}",
            "",
            "{",
            "  \"jobId\": \"MOB0002\"",
            "}",
            "",
            "> {%",
            "  client.test(\"ok\", function() { client.assert(response.status === 200); });",
            "%}",
            "",
            "### CMPN0011_DA_RsrcFile",
            "// 주석은 무시",
            "GET {{baseUrl}}/batch/rsrc",
            "    ?date={{today}}",
            "    &type=A",
            "Accept: application/json",
            "",
            "###",
            "{{baseUrl}}/health",
            "",
            "### 기본 인증",
            "# @name BASIC_JOB",
            "PUT http://host/api/close",
            "Authorization: Basic admin secret",
            "",
            "< ./body.json",
            "");

    @Test
    void parsesMultipleRequests() {
        HttpFileParser.Result r = HttpFileParser.parse(FILE);
        assertEquals(4, r.jobs.size());

        BatchJob a = r.jobs.get(0);
        assertEquals("MOB0002_DA_WMS_CMPN_IF", a.getId());              // # @name
        assertEquals("모바일 캠페인 연동", a.getDescription());            // ### 제목 → 설명
        assertEquals("POST", a.getMethod());
        assertEquals("{{baseUrl}}/batch/run", a.getUrl());                // HTTP/1.1 제거, 쿼리 분리
        assertEquals(2, a.getParams().size());
        assertEquals("fromDate", a.getParams().get(0).getKey());
        assertEquals("{{date-1d:yyyyMMdd}}", a.getParams().get(0).getValue());
        assertEquals(2, a.getHeaders().size());
        assertEquals("Bearer {{token}}", a.getHeaders().get(1).getValue());
        assertEquals("{\n  \"jobId\": \"MOB0002\"\n}", a.getBody());     // 응답 처리 스크립트 제외
        assertEquals(600, a.getTimeoutSec());                             // 10 m

        BatchJob b = r.jobs.get(1);
        assertEquals("CMPN0011_DA_RsrcFile", b.getId());                  // @name 없으면 ### 제목
        assertEquals("GET", b.getMethod());
        assertEquals("{{baseUrl}}/batch/rsrc", b.getUrl());
        assertEquals(2, b.getParams().size());                            // 여러 줄 쿼리스트링
        assertEquals("type", b.getParams().get(1).getKey());
        assertEquals("", b.getBody());

        BatchJob c = r.jobs.get(2);
        assertEquals("health", c.getId());                                // 제목도 없으면 URL 마지막 경로
        assertEquals("GET", c.getMethod());                               // METHOD 생략 = GET

        BatchJob d = r.jobs.get(3);
        assertEquals("BASIC_JOB", d.getId());
        assertEquals("Basic YWRtaW46c2VjcmV0", d.getHeaders().get(0).getValue());   // admin:secret
        assertEquals("", d.getBody());                                    // < ./파일 은 건너뜀
        assertTrue(r.warnings.get(0).contains("파일 본문"));

        assertEquals(2, r.variables.size());                              // @변수 = 값
        assertEquals("baseUrl", r.variables.get(0).getKey());
        assertEquals("http://10.0.0.1:8080", r.variables.get(0).getValue());
    }

    @Test
    void singleRequestWithoutSeparator() {
        HttpFileParser.Result r = HttpFileParser.parse("GET http://localhost:8080/batch/MOB0002?x=1\n");
        assertEquals(1, r.jobs.size());
        assertEquals("MOB0002", r.jobs.get(0).getId());
        assertEquals("x", r.jobs.get(0).getParams().get(0).getKey());
    }

    @Test
    void duplicateIdsGetSuffixAndUnsupportedMethodWarns() {
        HttpFileParser.Result r = HttpFileParser.parse("### JOB\nGET http://h/a\n\n### JOB\nHEAD http://h/b\n");
        assertEquals("JOB", r.jobs.get(0).getId());
        assertEquals("JOB_2", r.jobs.get(1).getId());
        assertEquals("GET", r.jobs.get(1).getMethod());
        assertTrue(r.warnings.get(0).contains("HEAD"));
    }

    @Test
    void noRequestIsError() {
        assertThrows(IllegalArgumentException.class, () -> HttpFileParser.parse("# 주석만\n@a = 1\n"));
    }

    @Test
    void environmentFile() {
        Map<String, List<KeyValue>> envs = HttpFileParser.parseEnvironments(
                "{\"$shared\":{\"token\":\"t0\",\"port\":8080},"
                        + "\"dev\":{\"baseUrl\":\"http://10.0.0.1:8080\",\"token\":\"dev-token\"},"
                        + "\"prod\":{\"baseUrl\":\"http://10.0.0.2:8080\",\"SSLConfiguration\":{\"x\":1}}}");
        assertEquals(2, envs.size());
        List<KeyValue> dev = envs.get("dev");
        assertEquals("dev-token", value(dev, "token"));                   // 환경 값이 $shared 보다 우선
        assertEquals("8080", value(dev, "port"));                         // 숫자는 문자열로
        assertEquals(3, envs.get("prod").size());                         // 객체 값(SSL 설정)은 건너뜀
    }

    private static String value(List<KeyValue> list, String key) {
        for (KeyValue kv : list) if (kv.getKey().equals(key)) return kv.getValue();
        return null;
    }
}

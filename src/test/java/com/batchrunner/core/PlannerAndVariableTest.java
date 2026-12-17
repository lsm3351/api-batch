package com.batchrunner.core;

import com.batchrunner.importer.CurlParser;
import com.batchrunner.importer.PostmanImporter;
import com.batchrunner.importer.ScheduleTableImporter;
import com.batchrunner.model.AppConfig;
import com.batchrunner.model.BatchJob;
import com.batchrunner.model.KeyValue;
import com.batchrunner.util.Json;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 누락 회차 계산, 변수 치환, 각종 가져오기 파서 검증. */
class PlannerAndVariableTest {

    private static LocalDateTime t(String s) {
        return LocalDateTime.parse(s.replace(' ', 'T'));
    }

    private static BatchJob job(String id, String cron) {
        BatchJob j = new BatchJob();
        j.setId(id);
        j.setCron(cron);
        j.setUrl("http://localhost/" + id);
        return j;
    }

    @Test
    void autoModeRunsDailyAllAndFrequentOnce() {
        BatchJob every5 = job("A_5MIN", "0 0/5 * * * ?");
        BatchJob daily = job("B_DAILY", "0 0 1 * * ?");
        // 이틀 동안 중단 → 일배치는 2회, 5분 배치는 마지막 1회
        MissedRunPlanner.Plan p = MissedRunPlanner.plan(Arrays.asList(every5, daily),
                t("2024-04-01 12:00:00"), t("2024-04-03 12:02:00"), MissedRunPlanner.Mode.AUTO, true, 500,
                CronExpression.DowMode.QUARTZ);
        assertEquals(3, p.items.size());
        // 예정 시각 순으로 정렬되어야 함
        assertEquals("B_DAILY", p.items.get(0).job.getId());
        assertEquals(t("2024-04-02 01:00:00"), p.items.get(0).baseTime);
        assertEquals(t("2024-04-03 01:00:00"), p.items.get(1).baseTime);
        assertEquals("A_5MIN", p.items.get(2).job.getId());
        assertEquals(t("2024-04-03 12:00:00"), p.items.get(2).baseTime);
    }

    @Test
    void allModeAndLimit() {
        BatchJob every5 = job("A_5MIN", "0 0/5 * * * ?");
        MissedRunPlanner.Plan p = MissedRunPlanner.plan(Arrays.asList(every5),
                t("2024-04-03 10:00:00"), t("2024-04-03 11:00:00"), MissedRunPlanner.Mode.ALL, true, 5,
                CronExpression.DowMode.QUARTZ);
        assertEquals(5, p.items.size());
        assertEquals(1, p.warnings.size());
    }

    @Test
    void disabledAndInvalidCronExcluded() {
        BatchJob off = job("OFF", "0 0/5 * * * ?");
        off.setEnabled(false);
        BatchJob bad = job("BAD", "x");
        MissedRunPlanner.Plan p = MissedRunPlanner.plan(Arrays.asList(off, bad),
                t("2024-04-03 10:00:00"), t("2024-04-03 11:00:00"), MissedRunPlanner.Mode.ALL, true, 500,
                CronExpression.DowMode.QUARTZ);
        assertEquals(0, p.items.size());
        assertEquals(1, p.warnings.size());
    }

    @Test
    void variables() {
        Map<String, String> vars = new HashMap<>();
        vars.put("baseUrl", "http://10.0.0.1:8080");
        vars.put("api", "{{baseUrl}}/api");
        VariableResolver r = new VariableResolver(vars, t("2024-04-03 01:00:00"));
        assertEquals("http://10.0.0.1:8080/api/run", r.resolve("{{api}}/run"));
        assertEquals("2024-04-03", r.resolve("{{date}}"));
        assertEquals("20240402", r.resolve("{{date-1d:yyyyMMdd}}"));
        assertEquals("2024-04-02", r.resolve("{{yesterday}}"));
        assertEquals("2024-03-01 01", r.resolve("{{ date-1M-2d:yyyy-MM-dd HH }}"));
        assertEquals("{{unknown}}", r.resolve("{{unknown}}"));
        assertTrue(r.getUnresolved().contains("unknown"));
    }

    @Test
    void prepareRequest() {
        AppConfig cfg = new AppConfig();
        cfg.getVariables().add(new KeyValue("baseUrl", "http://h"));
        cfg.getCommonHeaders().add(new KeyValue("X-Common", "1"));
        cfg.getCommonHeaders().add(new KeyValue("X-Override", "common"));
        BatchJob j = job("J", "");
        j.setUrl("{{baseUrl}}/batch");
        j.setMethod("POST");
        j.getParams().add(new KeyValue("fromDate", "{{date-1d:yyyyMMdd}}"));
        j.getParams().add(new KeyValue("name", "a b"));
        j.getHeaders().add(new KeyValue("x-override", "job"));
        j.setBody("{\"day\":\"{{date}}\"}");
        HttpExecutor.PreparedRequest p = HttpExecutor.prepare(j, cfg, t("2024-04-03 01:00:00"));
        assertEquals("http://h/batch?fromDate=20240402&name=a%20b", p.url);
        assertEquals("job", p.headers.get("x-override"));
        assertEquals(null, p.headers.get("X-Override"));
        assertEquals("{\"day\":\"2024-04-03\"}", p.body);
        assertTrue(p.headers.get("Content-Type").startsWith("application/json"));
    }

    @Test
    void excelPaste() {
        String text = "MOB0002_DA_WMS_CMPN_IF\t부품,설치kit WMS I/F 처리\tN\t\"Batch 에서 호출(부품,설치kit WMS I/F\n처리)\"\t0 0/5 * * * ?\t매 5분 마다\t\t2024-04-03 14:15:00\n"
                + "CMPN0011_DA_RsrcFile\t자재파일내역등록\tN\tERP 자재파일\t0 0 1 * * ?\t매 01시 00분 마다\tfromDate=previousday\t2024-04-03 01:00:00\n"
                + "작업ID\t설명\n";
        List<ScheduleTableImporter.Row> rows = ScheduleTableImporter.parse(text, CronExpression.DowMode.QUARTZ);
        assertEquals(2, rows.size());
        assertEquals("0 0/5 * * * ?", rows.get(0).cron);
        assertEquals("부품,설치kit WMS I/F 처리", rows.get(0).description);
        assertEquals("fromDate", rows.get(1).params.get(0).getKey());
        assertEquals("previousday", rows.get(1).params.get(0).getValue());
    }

    @Test
    void curl() {
        BatchJob j = CurlParser.parse("curl --location 'http://h:8080/batch/run?jobName=ABC&x=1' \\\n"
                + "--header 'Content-Type: application/json' \\\n--header 'Authorization: Bearer tk' \\\n"
                + "--data '{\"a\":1}'");
        assertEquals("POST", j.getMethod());
        assertEquals("http://h:8080/batch/run", j.getUrl());
        assertEquals(2, j.getParams().size());
        assertEquals("Bearer tk", j.getHeaders().get(1).getValue());
        assertEquals("{\"a\":1}", j.getBody());
    }

    @Test
    void postman() {
        String col = "{\"info\":{\"name\":\"c\"},\"variable\":[{\"key\":\"baseUrl\",\"value\":\"http://h\"}],"
                + "\"auth\":{\"type\":\"bearer\",\"bearer\":[{\"key\":\"token\",\"value\":\"{{token}}\"}]},"
                + "\"item\":[{\"name\":\"folder\",\"item\":[{\"name\":\"JOB1\",\"request\":{\"method\":\"GET\","
                + "\"header\":[{\"key\":\"X-A\",\"value\":\"1\"}],"
                + "\"url\":{\"raw\":\"{{baseUrl}}/run?d=1\",\"query\":[{\"key\":\"d\",\"value\":\"1\"}]}}}]},"
                + "{\"name\":\"JOB2\",\"request\":{\"method\":\"POST\",\"url\":\"{{baseUrl}}/p\","
                + "\"body\":{\"mode\":\"raw\",\"raw\":\"{\\\"k\\\":2}\"}}}]}";
        PostmanImporter.Result r = PostmanImporter.importCollection(col);
        assertEquals(2, r.jobs.size());
        assertEquals("{{baseUrl}}/run", r.jobs.get(0).getUrl());
        assertEquals("d", r.jobs.get(0).getParams().get(0).getKey());
        assertEquals("Bearer {{token}}", r.jobs.get(0).getHeaders().get(1).getValue());
        assertEquals("{\"k\":2}", r.jobs.get(1).getBody());
        assertEquals("baseUrl", r.variables.get(0).getKey());
    }

    @Test
    void jsonRoundTrip() {
        AppConfig c = new AppConfig();
        BatchJob j = job("J", "0 0 1 * * ?");
        j.setBody("{\n  \"한글\": \"값\\t\"\n}");
        c.getJobs().add(j);
        AppConfig back = AppConfig.fromMap(Json.obj(Json.parse(Json.write(c.toMap()))));
        assertEquals(j.getBody(), back.getJobs().get(0).getBody());
        assertEquals("0 0 1 * * ?", back.getJobs().get(0).getCron());
    }
}

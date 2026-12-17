package com.batchrunner.core;

import com.batchrunner.model.AppConfig;
import com.batchrunner.model.BatchJob;
import com.batchrunner.model.KeyValue;
import com.batchrunner.util.Json;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 본문 그리드 ↔ JSON 변환, 실행 시 JSON 본문 조립 */
class BodyGridTest {

    private static String compact(String json) {
        return Json.writeCompact(Json.parse(json));
    }

    @Test
    void buildsTypedNestedJson() {
        List<KeyValue> f = Arrays.asList(
                KeyValue.typed("batchId", BodyGrid.STRING, "CMPN0011"),
                KeyValue.typed("retry", BodyGrid.NUMBER, "3"),
                KeyValue.typed("rate", BodyGrid.NUMBER, "0.5"),
                KeyValue.typed("force", BodyGrid.BOOLEAN, "true"),
                KeyValue.typed("targets", BodyGrid.LIST, "A01, A02 ,A03"),
                KeyValue.typed("ids", BodyGrid.NUMLIST, "1, 2, 3"),
                KeyValue.typed("option.mode", BodyGrid.STRING, "FULL"),
                KeyValue.typed("option.level", BodyGrid.NUMBER, "2"),
                KeyValue.typed("items[0].code", BodyGrid.STRING, "X"),
                KeyValue.typed("items[0].qty", BodyGrid.NUMBER, "1"),
                KeyValue.typed("items[1].code", BodyGrid.STRING, "Y"),
                KeyValue.typed("tags[]", BodyGrid.STRING, "a"),
                KeyValue.typed("tags[]", BodyGrid.STRING, "b"),
                KeyValue.typed("extra", BodyGrid.JSON, "{\"k\": [1, true]}"),
                KeyValue.typed("memo", BodyGrid.NULL, ""),
                KeyValue.typed("code", BodyGrid.STRING, "007"),
                KeyValue.typed("autoNum", BodyGrid.AUTO, "12"),
                KeyValue.typed("autoStr", BodyGrid.AUTO, "007x"),
                KeyValue.typed("quote", BodyGrid.STRING, "say \"hi\""));
        List<String> err = new ArrayList<>();
        String json = BodyGrid.build(f, s -> s, err);
        assertTrue(err.isEmpty(), err.toString());
        assertEquals(compact("{\"batchId\":\"CMPN0011\",\"retry\":3,\"rate\":0.5,\"force\":true,"
                + "\"targets\":[\"A01\",\"A02\",\"A03\"],\"ids\":[1,2,3],\"option\":{\"mode\":\"FULL\",\"level\":2},"
                + "\"items\":[{\"code\":\"X\",\"qty\":1},{\"code\":\"Y\"}],\"tags\":[\"a\",\"b\"],"
                + "\"extra\":{\"k\":[1,true]},\"memo\":null,\"code\":\"007\",\"autoNum\":12,\"autoStr\":\"007x\","
                + "\"quote\":\"say \\\"hi\\\"\"}"), compact(json));
    }

    @Test
    void disabledAndEmptyRows() {
        KeyValue off = KeyValue.typed("off", BodyGrid.STRING, "x");
        off.setEnabled(false);
        List<String> err = new ArrayList<>();
        assertEquals("", BodyGrid.build(Arrays.asList(off, KeyValue.typed("  ", BodyGrid.STRING, "y")), s -> s, err));
        assertEquals("{\n  \"a\": \"1\"\n}", BodyGrid.build(Arrays.asList(off, KeyValue.typed("a", null, "1")), s -> s, err));
        assertEquals(compact("{\"l\":[]}"), compact(BodyGrid.build(Arrays.asList(KeyValue.typed("l", BodyGrid.LIST, "")), s -> s, err)));
        assertTrue(err.isEmpty());
    }

    @Test
    void reportsBadValues() {
        List<String> err = new ArrayList<>();
        BodyGrid.build(Arrays.asList(
                KeyValue.typed("n", BodyGrid.NUMBER, "abc"),
                KeyValue.typed("b", BodyGrid.BOOLEAN, "maybe"),
                KeyValue.typed("j", BodyGrid.JSON, "{oops"),
                KeyValue.typed("nl", BodyGrid.NUMLIST, "1, x"),
                KeyValue.typed("a.b", BodyGrid.STRING, "1"),
                KeyValue.typed("a", BodyGrid.STRING, "2"),        // a 는 이미 객체
                KeyValue.typed("[0]", BodyGrid.STRING, "3"),      // 이름 없이 시작
                KeyValue.typed("x[y]", BodyGrid.STRING, "4")), s -> s, err);
        assertEquals(7, err.size(), err.toString());
        assertTrue(err.get(0).startsWith("1행 'n'"), err.get(0));
    }

    @Test
    void variablesResolvedBeforeTyping() {
        AppConfig cfg = new AppConfig();
        cfg.getVariables().add(new KeyValue("baseUrl", "http://localhost:1"));
        cfg.getVariables().add(new KeyValue("n", "5"));
        cfg.getVariables().add(new KeyValue("name", "a\"b"));
        BatchJob job = new BatchJob();
        job.setMethod("POST");
        job.setUrl("{{baseUrl}}/run");
        job.setBodyMode(BatchJob.BODY_GRID);
        job.getBodyFields().add(KeyValue.typed("count", BodyGrid.NUMBER, "{{n}}"));
        job.getBodyFields().add(KeyValue.typed("name", BodyGrid.STRING, "{{name}}"));
        job.getBodyFields().add(KeyValue.typed("date", BodyGrid.STRING, "{{date}}"));
        HttpExecutor.PreparedRequest p = HttpExecutor.prepare(job, cfg, LocalDateTime.of(2026, 12, 16, 9, 0));
        assertTrue(p.errors.isEmpty(), p.errors.toString());
        assertTrue(p.unresolved.isEmpty(), p.unresolved.toString());
        assertEquals(compact("{\"count\":5,\"name\":\"a\\\"b\",\"date\":\"2026-12-16\"}"), compact(p.body));
        assertTrue(p.headers.get("Content-Type").startsWith("application/json"));

        // 숫자 타입에 숫자가 아닌 값이 치환되면 오류 → 실행하지 않음
        cfg.getVariables().get(1).setValue("five");
        HttpExecutor.PreparedRequest bad = HttpExecutor.prepare(job, cfg, LocalDateTime.now());
        assertFalse(bad.errors.isEmpty());
        ExecutionResult r = HttpExecutor.execute(job, cfg, LocalDateTime.now());
        assertFalse(r.success);

        // JSON 방식이면 기존처럼 텍스트 치환
        job.setBodyMode(BatchJob.BODY_JSON);
        job.setBody("{\"x\": \"{{n}}\"}");
        assertEquals("{\"x\": \"five\"}", HttpExecutor.prepare(job, cfg, LocalDateTime.now()).body);
    }

    @Test
    void jsonToGridAndBack() {
        String src = "{\"batchId\":\"B1\",\"count\":{{n}},\"date\":\"{{date-1d}}\",\"force\":false,\"rate\":1.5,"
                + "\"targets\":[\"A\",\"B\"],\"ids\":[1,2],\"opt\":{\"mode\":\"FULL\",\"deep\":{\"x\":null}},"
                + "\"items\":[{\"code\":\"X\"},{\"code\":\"Y\",\"qty\":2}],\"mixed\":[1,\"a\"],\"empty\":{},\"none\":[],"
                + "\"comma\":[\"a,b\"]}";
        List<KeyValue> rows = BodyGrid.fromJson(src);
        StringBuilder sb = new StringBuilder();
        for (KeyValue kv : rows) sb.append(kv.getKey()).append('|').append(kv.getType()).append('|').append(kv.getValue()).append('\n');
        assertEquals("batchId|string|B1\n"
                + "count|auto|{{n}}\n"
                + "date|string|{{date-1d}}\n"
                + "force|boolean|false\n"
                + "rate|number|1.5\n"
                + "targets|list|A, B\n"
                + "ids|numlist|1, 2\n"
                + "opt.mode|string|FULL\n"
                + "opt.deep.x|null|\n"
                + "items[0].code|string|X\n"
                + "items[1].code|string|Y\n"
                + "items[1].qty|number|2\n"
                + "mixed|json|[1, \"a\"]\n"
                + "empty|json|{}\n"
                + "none|list|\n"
                + "comma|json|[\"a,b\"]\n", sb.toString());

        // 그리드 → 화면용 JSON 텍스트: 숫자 자리 변수는 따옴표 없이 유지
        List<String> err = new ArrayList<>();
        String text = BodyGrid.toJsonText(rows, err);
        assertTrue(err.isEmpty(), err.toString());
        assertTrue(text.contains("\"count\": {{n}}"), text);
        // 다시 그리드로 바꿔도 같은 줄
        List<KeyValue> again = BodyGrid.fromJson(text);
        assertEquals(rows.size(), again.size());
        for (int i = 0; i < rows.size(); i++) {
            assertEquals(rows.get(i).getKey(), again.get(i).getKey());
            assertEquals(rows.get(i).getType(), again.get(i).getType());
            assertEquals(rows.get(i).getValue(), again.get(i).getValue());
        }
        // 실행용으로 조립하면 원래 JSON 과 같은 내용 (변수 치환 후)
        String built = BodyGrid.build(rows, s -> s.replace("{{n}}", "7").replace("{{date-1d}}", "20261215"), err);
        assertEquals(compact(src.replace("{{n}}", "7").replace("{{date-1d}}", "20261215")), compact(built));

        assertThrows(IllegalArgumentException.class, () -> BodyGrid.fromJson("[1,2]"));
        assertThrows(IllegalArgumentException.class, () -> BodyGrid.fromJson("{bad"));
        assertTrue(BodyGrid.fromJson("  ").isEmpty());
    }

    @Test
    void savedAndCopied() {
        BatchJob j = new BatchJob();
        j.setBodyMode(BatchJob.BODY_GRID);
        j.getBodyFields().add(KeyValue.typed("n", BodyGrid.NUMBER, "1"));
        BatchJob back = BatchJob.fromMap(Json.obj(Json.parse(Json.write(j.toMap()))));
        assertTrue(back.isGridBody());
        assertEquals("number", back.getBodyFields().get(0).getType());
        BatchJob c = back.copy();
        c.getBodyFields().get(0).setValue("2");
        assertEquals("1", back.getBodyFields().get(0).getValue());
        // 예전 설정 파일(bodyMode 없음)은 JSON 방식, 헤더에는 type 키를 쓰지 않음
        assertFalse(BatchJob.fromMap(new java.util.LinkedHashMap<>()).isGridBody());
        assertFalse(new KeyValue("a", "b").toMap().containsKey("type"));
    }
}

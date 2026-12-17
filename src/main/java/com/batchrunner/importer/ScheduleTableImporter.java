package com.batchrunner.importer;

import com.batchrunner.core.CronExpression;
import com.batchrunner.model.KeyValue;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 엑셀/배치관리 화면에서 복사한 표(탭 구분)를 읽어 작업ID·설명·크론·파라미터를 뽑아낸다.
 * 규칙: 1열 = 작업ID, 크론으로 해석되는 첫 셀 = 크론 ("매일 21:00", "매월 말일 23:30" 같은 일정 문장도 크론으로 변환),
 *       ID 다음의 첫 일반 텍스트 = 설명,
 *       key=value(&key=value) 형태 셀 = 쿼리 파라미터.
 */
public final class ScheduleTableImporter {

    public static class Row {
        public String id = "";
        public String description = "";
        public String cron = "";
        public List<KeyValue> params = new ArrayList<>();
        public String note = "";
    }

    private static final Pattern PARAMS = Pattern.compile("^[A-Za-z_][\\w.\\-]*=[^\\s=]*(&[A-Za-z_][\\w.\\-]*=[^\\s=]*)*$");
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9_.\\-]+$");

    private ScheduleTableImporter() { }

    /**
     * 붙여넣은 표 텍스트를 행 단위로 해석한다.
     * 1열이 작업 ID 형식(영문/숫자/_ . -)이 아닌 행(헤더, 빈 줄)은 건너뛴다.
     * 크론을 찾지 못한 행도 결과에 포함하되 note 에 사유를 적는다.
     */
    public static List<Row> parse(String text, CronExpression.DowMode dowMode) {
        List<Row> out = new ArrayList<>();
        for (List<String> cells : parseTsv(text)) {
            if (cells.isEmpty()) continue;
            Row r = new Row();
            r.id = cells.get(0).trim();
            if (r.id.isEmpty() || !ID.matcher(r.id).matches()) continue; // 헤더/빈 줄 제외
            for (int i = 1; i < cells.size(); i++) {
                String c = cells.get(i).trim().replaceAll("\\s+", " ");
                if (c.isEmpty()) continue;
                String fromText = r.cron.isEmpty() && !looksLikeCron(c) ? scheduleText(c, dowMode) : null;
                if (r.cron.isEmpty() && looksLikeCron(c) && CronExpression.validate(c, dowMode) == null) {
                    r.cron = c;
                } else if (fromText != null) {
                    r.cron = fromText;
                } else if (r.params.isEmpty() && PARAMS.matcher(c).matches()) {
                    for (String pair : c.split("&")) {
                        int eq = pair.indexOf('=');
                        r.params.add(new KeyValue(pair.substring(0, eq), pair.substring(eq + 1)));
                    }
                } else if (r.description.isEmpty() && !c.matches("^[YN]$")) {
                    r.description = c;
                }
            }
            if (r.cron.isEmpty()) r.note = "크론을 찾지 못함";
            out.add(r);
        }
        return out;
    }

    /**
     * "매일 21:00" 같은 일정 문장이면 크론, 아니면 null.
     * 설명 셀("매일 정산 배치")을 일정으로 잘못 읽지 않도록, 남는 낱말이 있으면 실패하는 변환기를 쓴다.
     */
    private static String scheduleText(String c, CronExpression.DowMode dowMode) {
        if (!c.matches(".*(\\d|매시|자정|정오).*")) return null;
        try {
            String cron = com.batchrunner.core.ScheduleText.toCron(c);
            return CronExpression.validate(cron, dowMode) == null ? cron : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** 크론처럼 보이는지 빠른 사전 검사 (5~7 토큰, 크론 문자만 사용). 최종 판단은 실제 파싱으로 한다 */
    private static boolean looksLikeCron(String c) {
        String[] t = c.split(" ");
        if (t.length < 5 || t.length > 7) return false;
        for (String s : t) if (!s.matches("[0-9A-Za-z*?/,\\-L#]+")) return false;
        return c.matches(".*[*?].*") || t.length >= 6;
    }

    /**
     * 엑셀 클립보드 형식(TSV) 파서.
     * 엑셀은 셀 안에 줄바꿈이 있으면 그 셀을 큰따옴표로 감싸고, 셀 안의 " 는 "" 로 바꿔 복사한다.
     * (화면 캡처의 "Batch 에서 호출(부품,설치kit WMS I/F\n처리)" 같은 셀)
     */
    public static List<List<String>> parseTsv(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inQuote = false;
        boolean cellStart = true;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inQuote) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cell.append('"'); i++; }
                    else inQuote = false;
                } else cell.append(ch);
                continue;
            }
            if (ch == '"' && cellStart) { inQuote = true; cellStart = false; continue; }
            if (ch == '\t') { row.add(cell.toString()); cell.setLength(0); cellStart = true; continue; }
            if (ch == '\r') continue;
            if (ch == '\n') {
                row.add(cell.toString()); cell.setLength(0); cellStart = true;
                rows.add(row); row = new ArrayList<>();
                continue;
            }
            cell.append(ch);
            cellStart = false;
        }
        if (cell.length() > 0 || !row.isEmpty()) { row.add(cell.toString()); rows.add(row); }
        return rows;
    }
}

package com.batchrunner.core;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {{변수}} 치환기 (Postman 문법 호환).
 * <pre>
 * {{baseUrl}}                  사용자 변수
 * {{date}} {{date:yyyyMMdd}}   기준 시각(복구 시 = 원래 예정 시각, 수동 실행 시 = 현재)
 * {{date-1d:yyyy-MM-dd}}       기준 시각 ± 오프셋 (s m h d w M y)
 * {{now:yyyy-MM-dd HH:mm:ss}}  실제 현재 시각
 * {{today}} {{yesterday}} {{tomorrow}}   기준 시각 기준 yyyy-MM-dd
 * {{$timestamp}} {{$guid}} {{$isoTimestamp}}
 * </pre>
 */
public final class VariableResolver {

    /** {{ 이름 }} 패턴. 앞뒤 공백 허용 */
    private static final Pattern VAR = Pattern.compile("\\{\\{\\s*([^{}]+?)\\s*\\}\\}");
    /** date / now + 오프셋(+1d-2h...) + :형식 */
    private static final Pattern DATE = Pattern.compile("^(date|now)((?:[+-]\\d+[smhdwMy])*)(?::(.+))?$");
    /** 오프셋 한 조각. 단위: s초 m분 h시 d일 w주 M월 y년 (분 m / 월 M 대소문자 구분) */
    private static final Pattern OFFSET = Pattern.compile("([+-])(\\d+)([smhdwMy])");

    /** 사용자 변수 (환경 변수 탭) */
    private final Map<String, String> vars;
    /** {{date}} 계열의 기준 시각 */
    private final LocalDateTime baseTime;
    /** 치환하지 못한 변수 이름 (실행 전 검증에 사용) */
    private final Set<String> unresolved = new LinkedHashSet<>();

    /**
     * @param vars     사용자 변수 (이름 → 값). 값 안에 다른 {{변수}} 를 써도 된다 (최대 5단계).
     * @param baseTime {{date}} 기준 시각. null 이면 현재 시각.
     */
    public VariableResolver(Map<String, String> vars, LocalDateTime baseTime) {
        this.vars = vars;
        this.baseTime = baseTime == null ? LocalDateTime.now() : baseTime;
    }

    public Set<String> getUnresolved() { return unresolved; }

    /** 문자열 안의 모든 {{...}} 를 치환. 찾지 못한 변수는 원문 그대로 두고 unresolved 에 기록 */
    public String resolve(String text) {
        return resolve(text, 0);
    }

    private String resolve(String text, int depth) {
        if (text == null || text.indexOf("{{") < 0) return text;
        Matcher m = VAR.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String token = m.group(1);
            String value = lookup(token, depth);
            if (value == null) {
                unresolved.add(token);
                value = m.group(0);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 변수 하나의 값을 찾는다. 우선순위: 사용자 변수 → 내장 변수(today 등) → 날짜식(date/now).
     * 사용자가 today 같은 이름으로 변수를 만들면 내장 변수보다 우선한다.
     *
     * @param depth 변수 안의 변수 치환 깊이 (순환 참조로 인한 무한 루프 방지)
     * @return 값, 해당 변수가 없으면 null
     */
    private String lookup(String token, int depth) {
        if (vars.containsKey(token)) {
            return depth < 5 ? resolve(vars.get(token), depth + 1) : vars.get(token);
        }
        switch (token) {
            case "today": return baseTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
            case "yesterday": return baseTime.minusDays(1).format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
            case "tomorrow": return baseTime.plusDays(1).format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
            case "$timestamp": return String.valueOf(System.currentTimeMillis() / 1000);
            case "$guid":
            case "$randomUUID": return UUID.randomUUID().toString();
            case "$isoTimestamp": return java.time.Instant.now().toString();
            default: break;
        }
        // 날짜식: {{date-1d:yyyyMMdd}} → 기준시각에서 1일 빼고 yyyyMMdd 형식으로
        Matcher dm = DATE.matcher(token);
        if (dm.matches()) {
            boolean now = dm.group(1).equals("now");
            LocalDateTime t = now ? LocalDateTime.now() : baseTime;
            Matcher om = OFFSET.matcher(dm.group(2));
            while (om.find()) {
                long n = Long.parseLong(om.group(2)) * (om.group(1).equals("-") ? -1 : 1);
                switch (om.group(3)) {
                    case "s": t = t.plusSeconds(n); break;
                    case "m": t = t.plusMinutes(n); break;
                    case "h": t = t.plusHours(n); break;
                    case "d": t = t.plusDays(n); break;
                    case "w": t = t.plusWeeks(n); break;
                    case "M": t = t.plusMonths(n); break;
                    case "y": t = t.plusYears(n); break;
                    default: break;
                }
            }
            String pattern = dm.group(3);
            if (pattern == null) pattern = now ? "yyyy-MM-dd HH:mm:ss" : "yyyy-MM-dd";
            if (pattern.equals("epoch")) return String.valueOf(t.atZone(ZoneId.systemDefault()).toEpochSecond());
            if (pattern.equals("epochMillis")) return String.valueOf(t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
            try {
                return t.format(DateTimeFormatter.ofPattern(pattern));
            } catch (IllegalArgumentException e) {
                return null;   // 잘못된 형식 문자열 → 미해석 변수로 처리되어 실행 전에 걸러진다
            }
        }
        return null;
    }

    /** 화면에 표시할 변수 문법 도움말 */
    public static String help() {
        return "■ 변수 문법 (Postman 과 동일한 {{ }} 형식)\n"
                + "  {{baseUrl}}                   환경 변수 탭에 등록한 값\n"
                + "  {{date}}                      기준 시각 yyyy-MM-dd\n"
                + "  {{date:yyyyMMddHHmmss}}       기준 시각을 원하는 형식으로\n"
                + "  {{date-1d:yyyyMMdd}}          기준 시각 - 1일 (단위 s m h d w M y, 조합 가능: date-1M+3d)\n"
                + "  {{today}} {{yesterday}} {{tomorrow}}   기준 시각 기준 yyyy-MM-dd\n"
                + "  {{now:yyyy-MM-dd HH:mm:ss}}   실제 현재 시각 (기준 시각과 무관)\n"
                + "  {{date:epoch}} {{date:epochMillis}}  유닉스 시간\n"
                + "  {{$timestamp}} {{$guid}} {{$isoTimestamp}}\n\n"
                + "■ 기준 시각\n"
                + "  - 누락 배치 복구: 원래 실행됐어야 할 예정 시각 (예: 01:00 배치를 15:00에 돌려도 01:00 기준)\n"
                + "  - 수동 실행: 지금 시각\n"
                + "  → 일배치의 날짜 파라미터를 {{date-1d:yyyyMMdd}} 처럼 쓰면 복구 시에도 정확한 날짜로 호출됩니다.\n";
    }
}

package com.batchrunner.core;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;

/**
 * 크론 표현식 파서 / 실행 시각 계산기.
 *
 * <h3>지원 형식</h3>
 * <pre>
 *  6~7자리 (Quartz / Spring @Scheduled)   초 분 시 일 월 요일 [년]
 *      예) 0 0/5 * * * ?        매 5분
 *          0 0 1 * * ?          매일 01:00
 *          0 0 1 1 * *          매월 1일 01:00
 *  5자리 (Unix crontab)                     분 시 일 월 요일   ← 초는 0 으로 간주
 *      예) 30 2 * * 0           매주 일요일 02:30
 * </pre>
 *
 * <h3>필드 문법</h3>
 * <ul>
 *   <li>{@code *} 모든 값, {@code ?} "지정 안 함"(일/요일 필드에서 사용)</li>
 *   <li>{@code 1,3,5} 목록, {@code 1-5} 범위, {@code 0/5} 또는 {@code *}{@code /5} 간격, {@code 10-30/5} 범위+간격</li>
 *   <li>월 이름 JAN~DEC, 요일 이름 SUN~SAT</li>
 *   <li>일 필드의 {@code L} = 그 달의 말일</li>
 * </ul>
 * 지원하지 않는 것: W(가까운 평일), 요일의 # (n번째 요일), nL(마지막 n요일).
 *
 * <h3>요일 숫자 차이 (중요)</h3>
 * Quartz 는 1=일요일 ~ 7=토요일, Spring/Unix 는 0(또는 7)=일요일, 1=월요일 ~ 6=토요일 이다.
 * 같은 "0 0 9 * * 2" 가 Quartz 에서는 월요일, Spring 에서는 화요일이 되므로
 * 서버가 사용하는 스케줄러에 맞게 {@link DowMode} 를 선택해야 한다 (설정 탭).
 * 요일을 이름(MON-FRI)으로 쓰면 두 방식 모두 같은 의미다.
 *
 * <h3>계산 방식</h3>
 * 각 필드를 허용되는 값의 집합(BitSet)으로 펼쳐 두고,
 * "날짜 → 시 → 분 → 초" 순서로 중첩 루프를 돌며 조건을 만족하는 시각을 찾는다.
 * 날짜 단위로 먼저 거르기 때문에 수개월 구간도 빠르게 계산된다.
 */
public final class CronExpression {

    /** 6~7자리 크론의 요일 숫자 해석 방식 */
    public enum DowMode { QUARTZ, SPRING }

    private static final String[] MONTH_NAMES = {"JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"};
    private static final String[] DOW_NAMES = {"SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT"};

    /** 사용자가 입력한 원문 (화면 표시용) */
    private final String expression;

    // 각 필드에서 허용되는 값의 집합. 예) 분 필드 "0/15" → {0, 15, 30, 45}
    private final BitSet seconds = new BitSet(60);
    private final BitSet minutes = new BitSet(60);
    private final BitSet hours = new BitSet(24);
    private final BitSet daysOfMonth = new BitSet(32);   // 1~31
    private final BitSet months = new BitSet(13);        // 1~12
    /** java.time.DayOfWeek 기준 1=월 ... 7=일 (입력 방식과 무관하게 내부는 이 기준으로 통일) */
    private final BitSet daysOfWeek = new BitSet(8);
    /** 년 필드(7번째). null 이면 모든 해 */
    private BitSet years;
    /** 일 필드에 L(말일)이 포함됐는지 */
    private boolean lastDayOfMonth;
    /** 일/요일 필드가 '?' 또는 '*' 였는지. 두 필드의 조합 규칙(matchesDay) 판단에 사용 */
    private boolean domQuestion, dowQuestion, domStar, dowStar;

    /** 반복문용 배열 캐시 (BitSet 순회보다 빠르고 역순 순회가 쉽다) */
    private int[] secArr, minArr, hourArr;

    private CronExpression(String expression) {
        this.expression = expression;
    }

    public String getExpression() { return expression; }

    /** Quartz 요일 기준으로 파싱 */
    public static CronExpression parse(String expr) {
        return parse(expr, DowMode.QUARTZ);
    }

    /**
     * 크론 문자열을 해석한다.
     *
     * @param mode 6~7자리일 때 요일 숫자 기준. 5자리(Unix)는 항상 0=일요일.
     * @throws IllegalArgumentException 문법 오류 (메시지에 어느 필드가 틀렸는지 포함)
     */
    public static CronExpression parse(String expr, DowMode mode) {
        if (expr == null || expr.trim().isEmpty()) throw new IllegalArgumentException("크론 표현식이 비어 있습니다.");
        String[] f = expr.trim().toUpperCase(Locale.ROOT).split("\\s+");
        boolean unix = false;
        if (f.length == 5) {
            // Unix 5자리 → 앞에 초 "0" 을 붙여 6자리처럼 처리
            unix = true;
            String[] g = new String[6];
            g[0] = "0";
            System.arraycopy(f, 0, g, 1, 5);
            f = g;
        } else if (f.length != 6 && f.length != 7) {
            throw new IllegalArgumentException("크론 필드 수가 잘못되었습니다(5, 6, 7자리만 지원): " + expr);
        }
        CronExpression c = new CronExpression(expr.trim());
        c.parseField(f[0], c.seconds, 0, 59, null, "초");
        c.parseField(f[1], c.minutes, 0, 59, null, "분");
        c.parseField(f[2], c.hours, 0, 23, null, "시");
        c.parseDom(f[3]);
        c.parseField(f[4], c.months, 1, 12, MONTH_NAMES, "월");
        c.parseDow(f[5], unix || mode == DowMode.SPRING);
        if (f.length == 7 && !f[6].equals("*") && !f[6].equals("?")) {
            c.years = new BitSet();
            c.parseField(f[6], c.years, 1970, 2199, null, "년");
        }
        c.secArr = c.seconds.stream().toArray();
        c.minArr = c.minutes.stream().toArray();
        c.hourArr = c.hours.stream().toArray();
        if (c.secArr.length == 0 || c.minArr.length == 0 || c.hourArr.length == 0 || c.months.isEmpty()) {
            throw new IllegalArgumentException("실행 시각이 없는 크론입니다: " + expr);
        }
        return c;
    }

    /** 문법 검사용. 정상이면 null, 오류면 메시지 */
    public static String validate(String expr, DowMode mode) {
        try {
            parse(expr, mode);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    /** 일(day-of-month) 필드: '?', '*', 'L' 특수 처리 후 나머지는 일반 필드 규칙 */
    private void parseDom(String field) {
        if (field.equals("?")) { domQuestion = true; daysOfMonth.set(1, 32); return; }
        if (field.equals("*")) { domStar = true; daysOfMonth.set(1, 32); return; }
        StringBuilder rest = new StringBuilder();
        for (String part : field.split(",")) {
            if (part.equals("L")) { lastDayOfMonth = true; continue; }   // "L" 또는 "1,L" 같은 조합 허용
            if (rest.length() > 0) rest.append(',');
            rest.append(part);
        }
        if (rest.length() > 0) parseField(rest.toString(), daysOfMonth, 1, 31, null, "일");
    }

    /**
     * 요일 필드. 입력 방식(Quartz/Spring)의 숫자 공간에서 먼저 범위/간격을 펼친 뒤
     * java.time 기준(1=월..7=일)으로 변환한다.
     * (먼저 변환하면 "SUN-SAT" 같은 범위의 순서가 깨지기 때문)
     */
    private void parseDow(String field, boolean zeroIsSunday) {
        if (field.equals("?")) { dowQuestion = true; daysOfWeek.set(1, 8); return; }
        if (field.equals("*")) { dowStar = true; daysOfWeek.set(1, 8); return; }
        if (field.contains("#") || field.contains("L") && !field.equals("L")) {
            throw new IllegalArgumentException("요일 필드의 #, nL 문법은 지원하지 않습니다: " + field);
        }
        BitSet raw = new BitSet();
        int min = zeroIsSunday ? 0 : 1;
        int max = 7;
        // 요일 이름 → 해당 방식의 숫자 (SUN 은 Spring 0 / Quartz 1)
        String normalized = field;
        for (int i = 0; i < DOW_NAMES.length; i++) {
            normalized = normalized.replace(DOW_NAMES[i], String.valueOf(zeroIsSunday ? i : i + 1));
        }
        if (normalized.equals("L")) normalized = zeroIsSunday ? "6" : "7"; // 요일 'L' 단독 = 토요일
        parseField(normalized, raw, min, max, null, "요일");
        for (int v = raw.nextSetBit(0); v >= 0; v = raw.nextSetBit(v + 1)) {
            int javaDow;
            if (zeroIsSunday) javaDow = (v == 0 || v == 7) ? 7 : v;   // 0,7=일 1=월 ... 6=토
            else javaDow = v == 1 ? 7 : v - 1;                        // 1=일 2=월 ... 7=토
            daysOfWeek.set(javaDow);
        }
    }

    /**
     * 일반 필드 파싱: 콤마 목록의 각 항목을 "범위[/간격]" 으로 해석해 bits 에 표시한다.
     * <pre>
     *   "*"      → min..max          "5"     → 5
     *   "1-5"    → 1,2,3,4,5         "0/15"  → 0,15,30,45 (시작값부터 max 까지 간격)
     *   "10-30/10" → 10,20,30        "*&#47;20" → min 부터 20 간격
     * </pre>
     *
     * @param names 이름 → 숫자 치환 목록 (월: JAN=1...). 배열 인덱스 + min 이 숫자가 된다.
     * @param label 오류 메시지용 필드 이름
     */
    private void parseField(String field, BitSet bits, int min, int max, String[] names, String label) {
        String f = field;
        if (names != null) {
            for (int i = 0; i < names.length; i++) f = f.replace(names[i], String.valueOf(i + min));
        }
        for (String part : f.split(",")) {
            if (part.isEmpty()) throw new IllegalArgumentException(label + " 필드 오류: " + field);
            int step = 1;
            String range = part;
            int slash = part.indexOf('/');
            if (slash >= 0) {
                step = parseNum(part.substring(slash + 1), label, field);
                if (step <= 0) throw new IllegalArgumentException(label + " 간격은 1 이상이어야 합니다: " + field);
                range = part.substring(0, slash);
            }
            int from, to;
            if (range.equals("*") || range.equals("?")) {
                from = min;
                to = max;
            } else if (range.contains("-")) {
                String[] ab = range.split("-");
                if (ab.length != 2) throw new IllegalArgumentException(label + " 범위 오류: " + field);
                from = parseNum(ab[0], label, field);
                to = parseNum(ab[1], label, field);
            } else {
                from = parseNum(range, label, field);
                to = slash >= 0 ? max : from;   // "0/5" 처럼 시작값만 있고 간격이 있으면 끝까지
            }
            if (from < min || to > max || from > to) {
                throw new IllegalArgumentException(label + " 값 범위(" + min + "~" + max + ") 초과: " + field);
            }
            for (int v = from; v <= to; v += step) bits.set(v);
        }
    }

    private static int parseNum(String s, String label, String field) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + " 필드 숫자 오류: " + field);
        }
    }

    // ------------------------------------------------------------------ 계산

    /**
     * 해당 날짜가 실행 대상 날짜인지 (월/년/일/요일 조건).
     * <p>일·요일 조합 규칙:
     * <ul>
     *   <li>한쪽이 '?' → 다른 쪽 조건만 본다 (Quartz 방식)</li>
     *   <li>한쪽이 '*' → 다른 쪽 조건만 본다</li>
     *   <li>둘 다 값이 지정됨 → 둘 중 하나만 맞아도 실행 (Unix cron 의 OR 규칙)</li>
     * </ul>
     */
    public boolean matchesDay(LocalDate d) {
        if (!months.get(d.getMonthValue())) return false;
        if (years != null && !years.get(d.getYear())) return false;
        boolean dom = daysOfMonth.get(d.getDayOfMonth()) || (lastDayOfMonth && d.getDayOfMonth() == d.lengthOfMonth());
        boolean dow = daysOfWeek.get(d.getDayOfWeek().getValue());
        if (domQuestion && dowQuestion) return true;
        if (domQuestion) return dow;
        if (dowQuestion) return dom;
        if (domStar && dowStar) return true;
        if (domStar) return dow;
        if (dowStar) return dom;
        return dom || dow;
    }

    /**
     * (from, to] 구간의 실행 시각 목록 (오름차순).
     * 시작 시각은 제외, 종료 시각은 포함한다. → "서버가 from 에 멈췄고 to 에 다시 떴다"면
     * from 에 정각 실행은 이미 됐다고 보고, to 정각 실행은 놓쳤다고 본다.
     *
     * @param limit 이 개수를 넘으면 limit+1 개에서 중단 (호출 측이 "너무 많음"을 알 수 있게)
     */
    public List<LocalDateTime> firesBetween(LocalDateTime fromExclusive, LocalDateTime toInclusive, int limit) {
        List<LocalDateTime> out = new ArrayList<>();
        if (!toInclusive.isAfter(fromExclusive)) return out;
        for (LocalDate d = fromExclusive.toLocalDate(); !d.isAfter(toInclusive.toLocalDate()); d = d.plusDays(1)) {
            if (!matchesDay(d)) continue;
            for (int h : hourArr) for (int m : minArr) for (int s : secArr) {
                LocalDateTime t = d.atTime(h, m, s);
                if (t.isAfter(fromExclusive) && !t.isAfter(toInclusive)) {
                    out.add(t);
                    if (out.size() > limit) return out;
                }
            }
        }
        return out;
    }

    /**
     * (from, to] 구간의 마지막 실행 시각. 없으면 null.
     * 종료일부터 거꾸로, 시/분/초도 큰 값부터 탐색하므로 첫 번째로 찾은 값이 곧 답이다.
     */
    public LocalDateTime lastFireBetween(LocalDateTime fromExclusive, LocalDateTime toInclusive) {
        for (LocalDate d = toInclusive.toLocalDate(); !d.isBefore(fromExclusive.toLocalDate()); d = d.minusDays(1)) {
            if (!matchesDay(d)) continue;
            for (int hi = hourArr.length - 1; hi >= 0; hi--)
                for (int mi = minArr.length - 1; mi >= 0; mi--)
                    for (int si = secArr.length - 1; si >= 0; si--) {
                        LocalDateTime t = d.atTime(hourArr[hi], minArr[mi], secArr[si]);
                        if (!t.isAfter(toInclusive) && t.isAfter(fromExclusive)) return t;
                    }
        }
        return null;
    }

    /** after 보다 뒤의 첫 실행 시각 (최대 5년 앞까지 탐색). 없으면 null (예: 지난 연도만 지정) */
    public LocalDateTime next(LocalDateTime after) {
        LocalDate end = after.toLocalDate().plusYears(5);
        for (LocalDate d = after.toLocalDate(); !d.isAfter(end); d = d.plusDays(1)) {
            if (!matchesDay(d)) continue;
            for (int h : hourArr) for (int m : minArr) for (int s : secArr) {
                LocalDateTime t = d.atTime(h, m, s);
                if (t.isAfter(after)) return t;
            }
        }
        return null;
    }

    /** after 이후 실행 시각 count 개 (편집 화면의 "다음: ..." 미리보기용) */
    public List<LocalDateTime> nextFires(LocalDateTime after, int count) {
        List<LocalDateTime> out = new ArrayList<>();
        LocalDateTime t = after;
        for (int i = 0; i < count; i++) {
            t = next(t);
            if (t == null) break;
            out.add(t);
        }
        return out;
    }

    /**
     * 대략적인 실행 주기(초) = base 이후 연속된 두 실행 시각의 차이.
     * 누락 복구의 "자동" 모드에서 일배치(전 회차 실행)인지 짧은 주기 배치(마지막 1회)인지 판단하는 데 쓴다.
     * 불규칙한 크론(예: 9시,18시)은 첫 간격 기준이라 근사치다.
     */
    public long approxIntervalSeconds(LocalDateTime base) {
        LocalDateTime a = next(base);
        if (a == null) return Long.MAX_VALUE;
        LocalDateTime b = next(a);
        if (b == null) return Long.MAX_VALUE;
        return java.time.Duration.between(a, b).getSeconds();
    }

    /** 사람이 읽기 쉬운 주기 설명 (작업 목록의 "주기" 열) */
    public String describeInterval() {
        long s = approxIntervalSeconds(LocalDateTime.now());
        if (s == Long.MAX_VALUE) return "-";
        if (s < 60) return s + "초 간격";
        if (s < 3600) return (s / 60) + "분 간격";
        if (s < 86400) return (s / 3600) + "시간 간격";
        if (s < 86400 * 7) return (s / 86400) + "일 간격";
        if (s < 86400 * 28) return "주 단위";
        return "월 단위 이상";
    }

    @Override
    public String toString() {
        return expression;
    }
}

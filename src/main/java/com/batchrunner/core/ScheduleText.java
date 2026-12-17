package com.batchrunner.core;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 날짜·시간으로 쓴 스케줄 ↔ 크론 변환, 한 번 실행(예약) 일시 해석.
 *
 * <h3>스케줄 문장 → 크론 ({@link #toCron})</h3>
 * <pre>
 *   매일 21:00                  → 0 0 21 * * ?
 *   매일 09:00, 18:00           → 0 0 9,18 * * ?        (분이 같아야 함)
 *   평일 08:30 / 주말 10시       → 0 30 8 ? * MON-FRI   /  0 0 10 ? * SAT,SUN
 *   매주 월,수,금 07:00          → 0 0 7 ? * MON,WED,FRI
 *   매월 1일 02:00              → 0 0 2 1 * ?
 *   매월 1, 15일 02:00          → 0 0 2 1,15 * ?
 *   매월 말일 23:30 / 말일 23:30 → 0 30 23 L * ?
 *   매월 1일, 말일 06:00         → 0 0 6 1,L * ?
 *   매년 1월 1일 00:00           → 0 0 0 1 1 ?
 *   10분마다 / 매 10분           → 0 0/10 * * * ?
 *   평일 09~18시 30분마다        → 0 0/30 9-18 ? * MON-FRI   (9:00 ~ 18:30)
 *   2시간마다                   → 0 0 0/2 * * ?
 *   매시 30분 / 매시 정각         → 0 30 * * * ?
 *   0 0 21 * * ?                → 그대로 (이미 크론이면 변환하지 않음)
 * </pre>
 * 시각: 21:00, 21:00:30, 21시, 21시 30분, 9시 반, 오후 9시, 자정, 정오.
 * 요일은 이름(MON..SUN)으로 만들기 때문에 설정의 요일 기준(Quartz/Spring)과 관계없이 같은 뜻이다.
 * 알아듣지 못한 낱말이 남으면 오류를 낸다 (엉뚱한 크론이 만들어지지 않도록).
 *
 * <h3>크론 → 문장 ({@link #describe})</h3>
 * 위 형태의 크론을 "매월 말일 23:30" 처럼 되돌린다. 해석할 수 없는 크론은 null.
 *
 * <h3>예약 일시 ({@link #parseDateTime})</h3>
 * 2026-12-20 21:00, 2026/12/20 21:00, 12-20 21:00(올해), 오늘 23:00, 내일 07:30, 모레 9시
 */
public final class ScheduleText {

    public static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final String[] DOW_KO = {"월", "화", "수", "목", "금", "토", "일"};
    private static final String[] DOW_EN = {"MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"};

    private ScheduleText() { }

    /** 이미 크론 형식인지 (5~7개 필드, 크론에 쓰는 글자만) */
    public static boolean isCron(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        String[] f = t.split("\\s+");
        return f.length >= 5 && f.length <= 7 && t.matches("[0-9A-Za-z*?/,#\\-\\s]+") && t.matches(".*[*?].*|.*\\d.*");
    }

    // ------------------------------------------------------------------ 문장 → 크론

    /**
     * 스케줄 문장을 크론(Quartz 6자리)으로 바꾼다. 이미 크론이면 그대로 돌려준다.
     *
     * @throws IllegalArgumentException 이해할 수 없는 문장 (어느 부분이 문제인지 메시지에 포함)
     */
    public static String toCron(String text) {
        if (text == null || text.trim().isEmpty()) throw new IllegalArgumentException("스케줄이 비어 있습니다.");
        String src = text.trim();
        if (isCron(src)) return src;

        String s = " " + src.replace('~', '-').replace('∼', '-').replace('－', '-').replace('，', ',')
                .replace('、', ',').replace('·', ',').replace('/', ',').replace('(', ' ').replace(')', ' ') + " ";

        // 1) 간격: "10분마다", "5분 간격", "매 10분", "2시간마다", "30초마다"
        String intervalUnit = null;
        int interval = 0;
        Matcher m = Pattern.compile("(\\d+)\\s*(초|분|시간)\\s*(마다|간격|단위|주기)").matcher(s);
        if (m.find()) {
            interval = Integer.parseInt(m.group(1));
            intervalUnit = m.group(2);
            s = cut(s, m);
        } else {
            m = Pattern.compile("매\\s+(\\d+)\\s*(초|분|시간)").matcher(s);
            if (m.find()) {
                interval = Integer.parseInt(m.group(1));
                intervalUnit = m.group(2);
                s = cut(s, m);
            }
        }

        // 2) 시간대: "09-18시", "9시-18시", "09:00-18:00" (간격과 함께 쓸 때)
        Integer winFrom = null, winTo = null;
        m = Pattern.compile("(?<![:\\d])(\\d{1,2})(?::00)?\\s*시?\\s*-\\s*(\\d{1,2})(?::00)?\\s*시?(?![\\d일월분])").matcher(s);
        if (intervalUnit != null || s.contains("매시")) {
            if (m.find()) {
                winFrom = Integer.parseInt(m.group(1));
                winTo = Integer.parseInt(m.group(2));
                if (winFrom > 23 || winTo > 23 || winFrom > winTo) throw new IllegalArgumentException("시간대가 잘못되었습니다: " + m.group().trim());
                s = cut(s, m);
            }
        }

        // 3) 매시 30분 / 매시 정각
        Integer everyHourMinute = null;
        m = Pattern.compile("매\\s*시간?\\s*(정각|(\\d{1,2})\\s*분)").matcher(s);
        if (m.find()) {
            everyHourMinute = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            if (everyHourMinute > 59) throw new IllegalArgumentException("분은 0~59 입니다: " + m.group().trim());
            s = cut(s, m);
        }

        // 4) 월: "1월", "3,6,9,12월", "1-3월" (월요일과 구분: 앞에 숫자가 있어야 함)
        String monthField = "*";
        m = Pattern.compile("(?<![:\\d])(\\d{1,2}(?:\\s*[,\\-]\\s*\\d{1,2})*)\\s*월(?!\\s*요)").matcher(s);
        if (m.find()) {
            monthField = numberList(m.group(1), 1, 12, "월");
            s = cut(s, m);
        }

        // 5) 일: "1일", "1,15일", "1-5일", "말일"
        List<String> domParts = new ArrayList<>();
        m = Pattern.compile("말\\s*일").matcher(s);
        boolean last = false;
        while (m.find()) last = true;
        s = s.replaceAll("말\\s*일", " ");
        String domRe = "(?<![:\\d])(\\d{1,2}(?:\\s*[,\\-]\\s*\\d{1,2})*)\\s*일(?!\\s*요)";
        m = Pattern.compile(domRe).matcher(s);
        while (m.find()) domParts.add(numberList(m.group(1), 1, 31, "일"));
        s = s.replaceAll(domRe, " ");
        if (last) domParts.add("L");

        // 6) 반복 단어 (요일 글자와 겹치므로 요일보다 먼저 지움)
        boolean daily = s.contains("매일");
        s = s.replaceAll("매일|매주|매월|매달|매년|매해|마다|정각|에|실행|씩", " ");

        // 7) 요일: 평일, 주말, 월~금, 월,수,금, 월요일
        TreeSet<Integer> dows = new TreeSet<>();
        if (s.contains("평일")) { for (int i = 0; i < 5; i++) dows.add(i); s = s.replace("평일", " "); }
        if (s.contains("주말")) { dows.add(5); dows.add(6); s = s.replace("주말", " "); }
        m = Pattern.compile("([월화수목금토일])(?:요일)?\\s*-\\s*([월화수목금토일])(?:요일)?").matcher(s);
        while (m.find()) {
            int a = dowIndex(m.group(1)), b = dowIndex(m.group(2));
            if (a > b) throw new IllegalArgumentException("요일 범위가 잘못되었습니다: " + m.group());
            for (int i = a; i <= b; i++) dows.add(i);
        }
        s = s.replaceAll("([월화수목금토일])(?:요일)?\\s*-\\s*([월화수목금토일])(?:요일)?", " ");
        m = Pattern.compile("([월화수목금토일])(?:요일)?").matcher(s);
        while (m.find()) dows.add(dowIndex(m.group(1)));
        s = s.replaceAll("([월화수목금토일])(?:요일)?", " ");

        // 8) 시각들
        List<int[]> times = new ArrayList<>();
        s = " " + s.replace("자정", " 0:00 ").replace("정오", " 12:00 ") + " ";
        m = Pattern.compile("(오전|오후)?\\s*(\\d{1,2})\\s*(?::\\s*(\\d{2})(?:\\s*:\\s*(\\d{2}))?|시\\s*반|시(?:\\s*(\\d{1,2})\\s*분)?(?:\\s*(\\d{1,2})\\s*초)?)").matcher(s);
        StringBuffer rest = new StringBuffer();
        while (m.find()) {
            int h = Integer.parseInt(m.group(2));
            int mi = m.group(3) != null ? Integer.parseInt(m.group(3)) : m.group(5) != null ? Integer.parseInt(m.group(5)) : m.group().contains("반") ? 30 : 0;
            int se = m.group(4) != null ? Integer.parseInt(m.group(4)) : m.group(6) != null ? Integer.parseInt(m.group(6)) : 0;
            if ("오후".equals(m.group(1)) && h < 12) h += 12;
            if ("오전".equals(m.group(1)) && h == 12) h = 0;
            if (h > 23 || mi > 59 || se > 59) throw new IllegalArgumentException("시각이 잘못되었습니다: " + m.group().trim());
            times.add(new int[]{h, mi, se});
            m.appendReplacement(rest, " ");
        }
        m.appendTail(rest);
        s = rest.toString();

        // 9) 남은 글자 검사
        String leftover = s.replaceAll("[\\s,]+", " ").trim();
        if (!leftover.isEmpty()) {
            throw new IllegalArgumentException("이해하지 못한 부분이 있습니다: '" + leftover + "'\n"
                    + "예) 매일 21:00 / 평일 09:00 / 매주 월,수 08:00 / 매월 1일 02:00 / 매월 말일 23:30 / 10분마다 / 매시 30분");
        }

        // ---- 크론 만들기
        if (!domParts.isEmpty() && !dows.isEmpty()) {
            throw new IllegalArgumentException("날짜(일)와 요일을 함께 지정할 수 없습니다. 둘 중 하나만 쓰세요.");
        }
        String dom = domParts.isEmpty() ? (dows.isEmpty() ? "*" : "?") : String.join(",", domParts);
        String dow = dows.isEmpty() ? "?" : dowField(dows);
        String hourWin = winFrom == null ? "*" : winFrom + "-" + winTo;
        String sec, min, hour;
        if (intervalUnit != null) {
            if (!times.isEmpty() || everyHourMinute != null) throw new IllegalArgumentException("간격(…마다)과 시각을 함께 쓸 수 없습니다. 시간대는 '09-18시 10분마다' 처럼 쓰세요.");
            if (interval <= 0) throw new IllegalArgumentException("간격은 1 이상이어야 합니다.");
            switch (intervalUnit) {
                case "초":
                    if (interval > 59) throw new IllegalArgumentException("초 간격은 1~59 입니다.");
                    sec = "0/" + interval; min = "*"; hour = hourWin;
                    break;
                case "분":
                    if (interval >= 60 && interval % 60 == 0) { sec = "0"; min = "0"; hour = hourStep(winFrom, winTo, interval / 60); }
                    else if (interval > 59) throw new IllegalArgumentException("분 간격은 1~59 (또는 60의 배수) 입니다.");
                    else { sec = "0"; min = interval == 1 ? "*" : "0/" + interval; hour = hourWin; }
                    break;
                default:
                    if (interval > 23) throw new IllegalArgumentException("시간 간격은 1~23 입니다.");
                    sec = "0"; min = "0"; hour = hourStep(winFrom, winTo, interval);
            }
        } else if (everyHourMinute != null) {
            if (!times.isEmpty()) throw new IllegalArgumentException("'매시 N분'과 시각을 함께 쓸 수 없습니다.");
            sec = "0"; min = String.valueOf(everyHourMinute); hour = hourWin;
        } else {
            if (times.isEmpty()) {
                throw new IllegalArgumentException("실행 시각을 입력하세요. 예) " + (daily || dom.equals("*") ? "매일 21:00" : src + " 21:00"));
            }
            int mi = times.get(0)[1], se = times.get(0)[2];
            TreeSet<Integer> hours = new TreeSet<>();
            for (int[] t : times) {
                if (t[1] != mi || t[2] != se) {
                    throw new IllegalArgumentException("분이 서로 다른 여러 시각은 크론 하나로 만들 수 없습니다 (예: 09:00, 18:30).\n"
                            + "같은 분으로 맞추거나 작업을 복제해 나눠 등록하세요.");
                }
                hours.add(t[0]);
            }
            sec = String.valueOf(se); min = String.valueOf(mi); hour = join(hours);
        }
        return sec + " " + min + " " + hour + " " + dom + " " + monthField + " " + dow;
    }

    private static String hourStep(Integer from, Integer to, int step) {
        if (from == null) return step == 1 ? "*" : "0/" + step;
        return step == 1 ? from + "-" + to : from + "-" + to + "/" + step;
    }

    private static String cut(String s, Matcher m) {
        return s.substring(0, m.start()) + " " + s.substring(m.end());
    }

    private static int dowIndex(String ko) {
        for (int i = 0; i < DOW_KO.length; i++) if (DOW_KO[i].equals(ko)) return i;
        throw new IllegalArgumentException("요일: " + ko);
    }

    /** 0=월..6=일 집합 → MON-FRI / SAT,SUN / MON,WED,FRI */
    private static String dowField(TreeSet<Integer> d) {
        List<String> parts = new ArrayList<>();
        List<Integer> l = new ArrayList<>(d);
        for (int i = 0; i < l.size(); ) {
            int j = i;
            while (j + 1 < l.size() && l.get(j + 1) == l.get(j) + 1) j++;
            if (j - i >= 2) parts.add(DOW_EN[l.get(i)] + "-" + DOW_EN[l.get(j)]);
            else for (int k = i; k <= j; k++) parts.add(DOW_EN[l.get(k)]);
            i = j + 1;
        }
        return String.join(",", parts);
    }

    /** "1, 15" / "1-5" → 크론 목록 (범위 검사 포함) */
    private static String numberList(String raw, int min, int max, String label) {
        List<String> out = new ArrayList<>();
        for (String p : raw.replaceAll("\\s", "").split(",")) {
            if (p.contains("-")) {
                String[] ab = p.split("-");
                int a = Integer.parseInt(ab[0]), b = Integer.parseInt(ab[1]);
                if (a < min || b > max || a > b) throw new IllegalArgumentException(label + "은(는) " + min + "~" + max + " 입니다: " + raw);
                out.add(a + "-" + b);
            } else {
                int v = Integer.parseInt(p);
                if (v < min || v > max) throw new IllegalArgumentException(label + "은(는) " + min + "~" + max + " 입니다: " + v + label);
                out.add(String.valueOf(v));
            }
        }
        return String.join(",", out);
    }

    private static String join(TreeSet<Integer> v) {
        StringBuilder b = new StringBuilder();
        for (int x : v) { if (b.length() > 0) b.append(','); b.append(x); }
        return b.toString();
    }

    // ------------------------------------------------------------------ 크론 → 문장

    /**
     * 크론을 "매월 말일 23:30", "평일 09:00, 18:00", "10분마다 (09~18시)" 같은 문장으로 바꾼다.
     * 간단한 형태만 지원하며, 해석할 수 없으면 null (호출 측은 주기 설명으로 대신 표시).
     *
     * @param mode 숫자 요일(1~7)을 해석할 기준
     */
    public static String describe(String cron, CronExpression.DowMode mode) {
        if (cron == null) return null;
        try {
            CronExpression.parse(cron, mode);   // 문법이 틀리면 null
        } catch (IllegalArgumentException e) {
            return null;
        }
        String[] f = cron.trim().toUpperCase(Locale.ROOT).split("\\s+");
        boolean unix = f.length == 5;
        if (unix) f = new String[]{"0", f[0], f[1], f[2], f[3], f[4]};
        if (f.length == 7 && !f[6].equals("*") && !f[6].equals("?")) return null;
        String sec = f[0], min = f[1], hour = f[2], dom = f[3], mon = f[4], dow = f[5];

        // 날짜 부분
        String day;
        boolean domAll = dom.equals("*") || dom.equals("?");
        boolean dowAll = dow.equals("*") || dow.equals("?");
        if (!domAll && !dowAll) return null;
        if (domAll && dowAll) day = mon.equals("*") ? "매일" : "";
        else if (!domAll) {
            List<String> parts = new ArrayList<>();
            boolean l = false;
            for (String p : dom.split(",")) {
                if (p.equals("L")) { l = true; continue; }
                if (!p.matches("\\d{1,2}(-\\d{1,2})?")) return null;
                parts.add(p.replace("-", "~"));
            }
            String d = parts.isEmpty() ? "" : String.join(", ", parts) + "일";
            if (l) d = d.isEmpty() ? "말일" : d + ", 말일";
            day = (mon.equals("*") ? "매월 " : "") + d;
        } else {
            String w = dowText(dow, unix || mode == CronExpression.DowMode.SPRING);
            if (w == null) return null;
            day = w;
        }
        String month = "";
        if (!mon.equals("*")) {
            if (!mon.matches("\\d{1,2}([,\\-]\\d{1,2})*")) return null;
            month = "매년 " + mon.replace("-", "~").replace(",", ", ") + "월 ";
            if (domAll && dowAll) day = "매일";
        }
        String full = (month + day).trim();
        // 간격·매시 스케줄은 "매일" 을 붙이지 않는다 (예: "10분마다")
        String prefix = full.equals("매일") ? "" : full;

        // 시각 부분
        boolean secZero = sec.equals("0");
        if (sec.matches("(0|\\*)/\\d+") && min.equals("*")) {
            return join(prefix, sec.substring(sec.indexOf('/') + 1) + "초마다" + window(hour));
        }
        if (!secZero && !sec.matches("\\d{1,2}")) return null;
        if (min.matches("(0|\\*)/\\d+") && secZero) return join(prefix, min.substring(min.indexOf('/') + 1) + "분마다" + window(hour));
        if (min.equals("*") && secZero) return join(prefix, "1분마다" + window(hour));
        if (min.equals("0") && secZero && hour.matches("((0|\\*)|\\d{1,2}-\\d{1,2})/\\d+")) {
            String step = hour.substring(hour.indexOf('/') + 1);
            String base = hour.substring(0, hour.indexOf('/'));
            return join(prefix, step + "시간마다" + (base.contains("-") ? window(base) : ""));
        }
        if (min.matches("\\d{1,2}") && (hour.equals("*") || hour.matches("\\d{1,2}-\\d{1,2}"))) {
            return join(prefix, (min.equals("0") ? "매시 정각" : "매시 " + Integer.parseInt(min) + "분") + window(hour));
        }
        if (!min.matches("\\d{1,2}") || !hour.matches("\\d{1,2}(,\\d{1,2})*")) return null;
        List<String> times = new ArrayList<>();
        for (String h : hour.split(",")) {
            times.add(String.format("%02d:%02d", Integer.parseInt(h), Integer.parseInt(min)) + (secZero ? "" : String.format(":%02d", Integer.parseInt(sec))));
        }
        return join(full, String.join(", ", times));
    }

    private static String join(String prefix, String time) {
        return prefix.isEmpty() ? time : prefix + " " + time;
    }

    private static String window(String hour) {
        if (hour.equals("*")) return "";
        if (hour.matches("\\d{1,2}-\\d{1,2}")) {
            String[] ab = hour.split("-");
            return String.format(" (%02d~%02d시)", Integer.parseInt(ab[0]), Integer.parseInt(ab[1]));
        }
        return "";
    }

    /** 요일 필드 → "평일" / "주말" / "매주 월, 수, 금". 숫자 요일은 기준에 맞게 변환 */
    private static String dowText(String dow, boolean zeroIsSunday) {
        String d = dow;
        for (int i = 0; i < 7; i++) {
            // 이름 → 0=월..6=일 인덱스 표기로 통일 (임시 문자 a~g)
            d = d.replace(DOW_EN[i], String.valueOf((char) ('a' + i)));
        }
        StringBuilder norm = new StringBuilder();
        for (char c : d.toCharArray()) {
            if (Character.isDigit(c)) {
                int v = c - '0';
                int idx;
                if (zeroIsSunday) idx = (v == 0 || v == 7) ? 6 : v - 1;
                else { if (v < 1 || v > 7) return null; idx = v == 1 ? 6 : v - 2; }
                norm.append((char) ('a' + idx));
            } else norm.append(c);
        }
        TreeSet<Integer> set = new TreeSet<>();
        for (String p : norm.toString().split(",")) {
            if (p.matches("[a-g]-[a-g]")) {
                int a = p.charAt(0) - 'a', b = p.charAt(2) - 'a';
                if (a > b) return null;
                for (int i = a; i <= b; i++) set.add(i);
            } else if (p.matches("[a-g]")) set.add(p.charAt(0) - 'a');
            else return null;
        }
        if (set.size() == 7) return "매일";
        if (set.equals(new TreeSet<>(java.util.Arrays.asList(0, 1, 2, 3, 4)))) return "평일";
        if (set.equals(new TreeSet<>(java.util.Arrays.asList(5, 6)))) return "주말";
        List<String> ko = new ArrayList<>();
        for (int i : set) ko.add(DOW_KO[i]);
        return "매주 " + String.join(", ", ko);
    }

    // ------------------------------------------------------------------ 예약 일시

    /**
     * 한 번 실행할 일시를 해석한다 (초는 0).
     * 2026-12-20 21:00 / 2026.12.20 21:00 / 20261220 2100 / 12-20 21:00(올해, 지났으면 내년) / 오늘·내일·모레 21:00
     *
     * @throws IllegalArgumentException 해석 실패
     */
    public static LocalDateTime parseDateTime(String text, LocalDateTime now) {
        if (text == null || text.trim().isEmpty()) throw new IllegalArgumentException("일시가 비어 있습니다.");
        String s = text.trim().replace('/', '-').replace('.', '-');
        LocalDate date = null;
        Matcher m;
        if (s.startsWith("오늘")) { date = now.toLocalDate(); s = s.substring(2); }
        else if (s.startsWith("내일")) { date = now.toLocalDate().plusDays(1); s = s.substring(2); }
        else if (s.startsWith("모레")) { date = now.toLocalDate().plusDays(2); s = s.substring(2); }
        else if ((m = Pattern.compile("^(\\d{4})-?(\\d{1,2})-?(\\d{1,2})").matcher(s)).find()) {
            date = safeDate(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), text);
            s = s.substring(m.end());
        } else if ((m = Pattern.compile("^(\\d{1,2})-(\\d{1,2})(?=\\s)").matcher(s)).find()) {
            date = safeDate(now.getYear(), Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), text);
            s = s.substring(m.end());
        } else if ((m = Pattern.compile("^(\\d{1,2})\\s*월\\s*(\\d{1,2})\\s*일").matcher(s)).find()) {
            date = safeDate(now.getYear(), Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), text);
            s = s.substring(m.end());
        }
        if (date == null) throw new IllegalArgumentException("날짜를 알 수 없습니다: " + text + "  (예: 2026-12-20 21:00, 내일 07:30)");
        s = s.trim();
        int h, mi;
        if ((m = Pattern.compile("^(오전|오후)?\\s*(\\d{1,2})\\s*(?::\\s*(\\d{2})|시(?:\\s*(\\d{1,2})\\s*분|\\s*반)?)\\s*$").matcher(s)).find()) {
            h = Integer.parseInt(m.group(2));
            mi = m.group(3) != null ? Integer.parseInt(m.group(3)) : m.group(4) != null ? Integer.parseInt(m.group(4)) : m.group().contains("반") ? 30 : 0;
            if ("오후".equals(m.group(1)) && h < 12) h += 12;
            if ("오전".equals(m.group(1)) && h == 12) h = 0;
        } else if ((m = Pattern.compile("^(\\d{2})(\\d{2})$").matcher(s)).find()) {
            h = Integer.parseInt(m.group(1));
            mi = Integer.parseInt(m.group(2));
        } else {
            throw new IllegalArgumentException("시각을 알 수 없습니다: " + text + "  (예: 2026-12-20 21:00)");
        }
        if (h > 23 || mi > 59) throw new IllegalArgumentException("시각이 잘못되었습니다: " + text);
        LocalDateTime t = date.atTime(h, mi);
        // 연도 없이 쓴 날짜가 이미 지났으면 내년으로
        boolean noYear = !text.trim().matches("^\\d{4}.*") && !text.trim().matches("^(오늘|내일|모레).*");
        if (noYear && !t.isAfter(now)) t = t.plusYears(1);
        return t;
    }

    private static LocalDate safeDate(int y, int mo, int d, String text) {
        try {
            return LocalDate.of(y, mo, d);
        } catch (java.time.DateTimeException e) {
            throw new IllegalArgumentException("없는 날짜입니다: " + text);
        }
    }
}

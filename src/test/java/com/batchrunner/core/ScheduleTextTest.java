package com.batchrunner.core;

import com.batchrunner.model.AppConfig;
import com.batchrunner.model.BatchJob;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 날짜·시간 스케줄 문장 ↔ 크론, 한 번 실행 예약 */
class ScheduleTextTest {

    private static final CronExpression.DowMode Q = CronExpression.DowMode.QUARTZ;

    @Test
    void sentencesToCron() {
        assertEquals("0 0 21 * * ?", ScheduleText.toCron("매일 21:00"));
        assertEquals("0 0 21 * * ?", ScheduleText.toCron("매일 오후 9시"));
        assertEquals("0 30 9 * * ?", ScheduleText.toCron("9시 반"));
        assertEquals("0 0 9,18 * * ?", ScheduleText.toCron("매일 09:00, 18:00"));
        assertEquals("0 30 8 ? * MON-FRI", ScheduleText.toCron("평일 08:30"));
        assertEquals("0 0 10 ? * SAT,SUN", ScheduleText.toCron("주말 10시"));
        assertEquals("0 0 7 ? * MON,WED,FRI", ScheduleText.toCron("매주 월,수,금 07:00"));
        assertEquals("0 0 7 ? * MON-FRI", ScheduleText.toCron("매주 월~금 07:00"));
        assertEquals("0 0 6 ? * SUN", ScheduleText.toCron("일요일 06:00"));
        assertEquals("0 0 2 1 * ?", ScheduleText.toCron("매월 1일 02:00"));
        assertEquals("0 0 2 1,15 * ?", ScheduleText.toCron("매월 1, 15일 02:00"));
        assertEquals("0 0 2 1-5 * ?", ScheduleText.toCron("매월 1~5일 2시"));
        assertEquals("0 30 23 L * ?", ScheduleText.toCron("매월 말일 23:30"));
        assertEquals("0 30 23 L * ?", ScheduleText.toCron("말일 23시 30분"));
        assertEquals("0 0 6 1,L * ?", ScheduleText.toCron("매월 1일, 말일 06:00"));
        assertEquals("0 0 0 1 1 ?", ScheduleText.toCron("매년 1월 1일 자정"));
        assertEquals("0 0/10 * * * ?", ScheduleText.toCron("10분마다"));
        assertEquals("0 0/5 * * * ?", ScheduleText.toCron("매 5분"));
        assertEquals("0 0 0/2 * * ?", ScheduleText.toCron("2시간마다"));
        assertEquals("0 0/30 9-18 ? * MON-FRI", ScheduleText.toCron("평일 09~18시 30분마다"));
        assertEquals("0 30 * * * ?", ScheduleText.toCron("매시 30분"));
        assertEquals("0 0 * * * ?", ScheduleText.toCron("매시 정각"));
        assertEquals("0 0 21 ? * MON", ScheduleText.toCron("21:00 월요일"));       // 21:00 뒤 '월'을 월(month)로 읽지 않음
        assertEquals("0 0/5 * * * ?", ScheduleText.toCron("0 0/5 * * * ?"));     // 이미 크론이면 그대로
    }

    @Test
    void badSentencesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> ScheduleText.toCron("매일 정산 배치"));      // 모르는 낱말
        assertThrows(IllegalArgumentException.class, () -> ScheduleText.toCron("매월 1일"));          // 시각 없음
        assertThrows(IllegalArgumentException.class, () -> ScheduleText.toCron("매일 09:00, 18:30")); // 분이 다름
        assertThrows(IllegalArgumentException.class, () -> ScheduleText.toCron("매월 32일 09:00"));
        assertThrows(IllegalArgumentException.class, () -> ScheduleText.toCron("매월 1일 월요일 09:00")); // 날짜+요일
        assertThrows(IllegalArgumentException.class, () -> ScheduleText.toCron("매일 25:00"));
    }

    @Test
    void generatedCronsAreValidAndFireCorrectly() {
        CronExpression last = CronExpression.parse(ScheduleText.toCron("매월 말일 23:30"), Q);
        assertEquals(LocalDateTime.of(2027, 2, 28, 23, 30), last.next(LocalDateTime.of(2027, 2, 1, 0, 0)));
        CronExpression wk = CronExpression.parse(ScheduleText.toCron("평일 08:30"), Q);
        assertEquals(LocalDateTime.of(2026, 12, 21, 8, 30), wk.next(LocalDateTime.of(2026, 12, 19, 0, 0)));   // 토 → 월
        // Spring 요일 기준에서도 같은 뜻 (요일을 이름으로 만들기 때문)
        CronExpression wkS = CronExpression.parse(ScheduleText.toCron("평일 08:30"), CronExpression.DowMode.SPRING);
        assertEquals(LocalDateTime.of(2026, 12, 21, 8, 30), wkS.next(LocalDateTime.of(2026, 12, 19, 0, 0)));
    }

    @Test
    void cronToSentenceRoundTrip() {
        for (String s : Arrays.asList("매일 21:00", "평일 09:00, 18:00", "주말 10:00", "매주 월, 수, 금 07:00", "매월 1일 02:00",
                "매월 1, 15일 02:00", "매월 말일 23:30", "매월 1일, 말일 06:00", "10분마다", "2시간마다", "매시 30분",
                "평일 30분마다 (09~18시)")) {
            String cron = ScheduleText.toCron(s);
            assertEquals(s, ScheduleText.describe(cron, Q), "describe(" + cron + ")");
        }
        assertEquals("매주 월 09:00", ScheduleText.describe("0 0 9 ? * 2", Q));        // Quartz 2 = 월
        assertEquals("매주 화 09:00", ScheduleText.describe("0 0 9 ? * 2", CronExpression.DowMode.SPRING));
        assertEquals("매주 일 02:30", ScheduleText.describe("30 2 * * 0", Q));          // Unix 5자리
        assertNull(ScheduleText.describe("0 0 9 ? * 2#1", Q));                          // 지원 안 함 → null
    }

    @Test
    void reservationDateTimes() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 16, 10, 0);
        assertEquals(LocalDateTime.of(2026, 12, 20, 21, 0), ScheduleText.parseDateTime("2026-12-20 21:00", now));
        assertEquals(LocalDateTime.of(2026, 12, 20, 21, 0), ScheduleText.parseDateTime("2026/12/20 21:00", now));
        assertEquals(LocalDateTime.of(2026, 12, 20, 21, 0), ScheduleText.parseDateTime("20261220 2100", now));
        assertEquals(LocalDateTime.of(2026, 12, 17, 7, 30), ScheduleText.parseDateTime("내일 07:30", now));
        assertEquals(LocalDateTime.of(2026, 12, 18, 21, 0), ScheduleText.parseDateTime("모레 오후 9시", now));
        assertEquals(LocalDateTime.of(2026, 12, 31, 23, 0), ScheduleText.parseDateTime("12-31 23:00", now));
        assertEquals(LocalDateTime.of(2027, 1, 5, 9, 0), ScheduleText.parseDateTime("1월 5일 9시", now));    // 지났으면 내년
        assertThrows(IllegalArgumentException.class, () -> ScheduleText.parseDateTime("2026-02-30 09:00", now));
        assertThrows(IllegalArgumentException.class, () -> ScheduleText.parseDateTime("다음주 9시", now));
    }

    @Test
    void schedulerRunsReservationOnceAndRemovesIt() throws Exception {
        AppConfig cfg = new AppConfig();
        BatchJob a = new BatchJob();
        a.setId("A");
        a.setUrl("http://127.0.0.1:1/none");
        a.setReservations(Arrays.asList("2026-12-16 21:00", "2026-12-20 21:00"));
        BatchJob off = new BatchJob();
        off.setId("OFF");
        off.setEnabled(false);
        off.setReservations(Arrays.asList("2026-12-16 21:00"));
        cfg.getJobs().add(a);
        cfg.getJobs().add(off);
        BatchRunner runner = new BatchRunner(cfg, new HistoryLog(Files.createTempDirectory("br-test")));
        Scheduler s = new Scheduler(cfg, runner, () -> Q);
        AtomicInteger saved = new AtomicInteger();
        s.onReservationsChanged(saved::incrementAndGet);

        s.tick(LocalDateTime.of(2026, 12, 16, 20, 59, 59));
        assertEquals(2, a.getReservations().size());                       // 아직 아님
        s.tick(LocalDateTime.of(2026, 12, 16, 21, 0, 0));
        assertEquals(Arrays.asList("2026-12-20 21:00"), a.getReservations()); // 실행 후 지워짐, 다음 예약은 남음
        assertTrue(off.getReservations().isEmpty());                        // 사용 해제 작업은 실행 없이 삭제
        assertEquals(2, saved.get());                                       // 저장 알림
        runner.cancelAll();
        assertEquals(LocalDateTime.of(2026, 12, 20, 21, 0), a.nextReservation(LocalDateTime.of(2026, 12, 16, 22, 0)));
        assertEquals("2026-12-20 21:00", BatchJob.fromMap(a.toMap()).getReservations().get(0));   // 저장/로드
    }
}

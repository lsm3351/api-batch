package com.batchrunner.core;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 크론 해석/계산 검증. 화면 캡처에 있던 실제 크론 표현식들을 사용한다. */
class CronExpressionTest {

    private static LocalDateTime t(String s) {
        return LocalDateTime.parse(s.replace(' ', 'T'));
    }

    @Test
    void every5Minutes() {
        // MOB0002_DA_WMS_CMPN_IF : 0 0/5 * * * ?  (매 5분)
        CronExpression c = CronExpression.parse("0 0/5 * * * ?");
        List<LocalDateTime> f = c.firesBetween(t("2024-04-03 14:00:00"), t("2024-04-03 14:30:00"), 100);
        assertEquals(6, f.size()); // 14:05 ~ 14:30 (시작 시각은 제외, 종료 시각은 포함)
        assertEquals(t("2024-04-03 14:05:00"), f.get(0));
        assertEquals(t("2024-04-03 14:30:00"), f.get(5));
    }

    @Test
    void bothDomAndDowStar() {
        // IS0019_HO_instStdgInvs : 0 0/10 * * * *  (Quartz 규칙상 ? 필요하지만 허용)
        CronExpression c = CronExpression.parse("0 0/10 * * * *");
        assertEquals(t("2024-04-03 14:10:00"), c.next(t("2024-04-03 14:00:00")));
    }

    @Test
    void monthlyFirstDay() {
        // CMPN0004_MO_CrtnCmpnUprc : 0 0 1 1 * *  (매월 1일 01시)
        CronExpression c = CronExpression.parse("0 0 1 1 * *");
        assertEquals(t("2024-05-01 01:00:00"), c.next(t("2024-04-01 01:00:00")));
        assertEquals("월 단위 이상", c.describeInterval());
    }

    @Test
    void dailyAt1() {
        // CMPN0011_DA_RsrcFile : 0 0 1 * * ?  (매일 01시)
        CronExpression c = CronExpression.parse("0 0 1 * * ?");
        List<LocalDateTime> f = c.firesBetween(t("2024-04-01 00:00:00"), t("2024-04-03 23:59:00"), 100);
        assertEquals(3, f.size());
        assertEquals(t("2024-04-03 01:00:00"), c.lastFireBetween(t("2024-04-01 00:00:00"), t("2024-04-03 23:59:00")));
    }

    @Test
    void quartzDayOfWeek() {
        // Quartz: 2 = 월요일. 2024-04-01 은 월요일
        CronExpression c = CronExpression.parse("0 0 9 ? * 2", CronExpression.DowMode.QUARTZ);
        assertEquals(t("2024-04-01 09:00:00"), c.next(t("2024-03-30 00:00:00")));
        CronExpression names = CronExpression.parse("0 0 9 ? * MON-FRI");
        assertEquals(t("2024-04-01 09:00:00"), names.next(t("2024-03-30 00:00:00"))); // 토요일 다음 → 월요일
    }

    @Test
    void springDayOfWeek() {
        // Spring: 1 = 월요일
        CronExpression c = CronExpression.parse("0 0 9 * * 1", CronExpression.DowMode.SPRING);
        assertEquals(t("2024-04-01 09:00:00"), c.next(t("2024-03-30 00:00:00")));
    }

    @Test
    void unixFiveFields() {
        CronExpression c = CronExpression.parse("30 2 * * 0"); // 매주 일요일 02:30
        assertEquals(t("2024-04-07 02:30:00"), c.next(t("2024-04-03 00:00:00")));
    }

    @Test
    void lastDayOfMonth() {
        CronExpression c = CronExpression.parse("0 0 23 L * ?");
        assertEquals(t("2024-02-29 23:00:00"), c.next(t("2024-02-01 00:00:00")));
    }

    @Test
    void noFireInWindow() {
        CronExpression c = CronExpression.parse("0 0 1 * * ?");
        assertNull(c.lastFireBetween(t("2024-04-03 02:00:00"), t("2024-04-03 23:00:00")));
    }

    @Test
    void invalid() {
        assertThrows(IllegalArgumentException.class, () -> CronExpression.parse("0 0 25 * * ?"));
        assertThrows(IllegalArgumentException.class, () -> CronExpression.parse("hello"));
        assertNotNull(CronExpression.validate("0 0/0 * * * ?", CronExpression.DowMode.QUARTZ));
    }
}

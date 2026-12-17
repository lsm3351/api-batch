package com.batchrunner.core;

import com.batchrunner.model.BatchJob;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 서버 중단 구간 동안 실행되지 못한 배치 회차를 계산한다 ("누락 배치 복구" 탭 / CLI --recover).
 *
 * <h3>예시</h3>
 * 서버가 2024-04-03 00:30 에 내려가 02:30 에 다시 떴다면 (from=00:30, to=02:30):
 * <pre>
 *   0 0/5 * * * ?   (5분 배치)   → 00:35, 00:40, ... 02:30  (24회)
 *   0 0 1 * * ?     (01시 일배치) → 01:00                      (1회)
 *   0 0 1 1 * *     (매월 1일)    → 없음
 * </pre>
 * 5분 배치를 24번 다 돌릴 필요는 보통 없으므로 실행 방식(Mode)을 고를 수 있다.
 *
 * <h3>결과 정렬</h3>
 * 예정 시각 오름차순 → 같은 시각이면 "배치 작업" 탭의 목록 순서.
 * 실제 서버에서 돌았을 순서대로 재현되므로 배치 간 선후관계가 지켜진다.
 */
public final class MissedRunPlanner {

    /** 누락 회차를 얼마나 실행할지 */
    public enum Mode {
        /** 주기가 23시간 이상(일·주·월 배치)이면 모든 회차, 그보다 짧으면 마지막 1회 */
        AUTO("자동 (일·주·월 배치는 전 회차, 1일 미만 주기 배치는 마지막 1회)"),
        /** 누락된 모든 회차 (작업당 최대 회차 설정까지) */
        ALL("누락된 모든 회차"),
        /** 작업마다 가장 최근 회차 1번만 */
        LAST_ONLY("작업별 마지막 1회만");

        public final String label;
        Mode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** 계산 결과: 실행 항목 + 경고(크론 없음/오류, 회차 초과) */
    public static class Plan {
        public final List<RunItem> items = new ArrayList<>();
        public final List<String> warnings = new ArrayList<>();
    }

    private MissedRunPlanner() { }

    /**
     * @param from        중단 시작 시각 (이 시각 "이후" 예정분부터 포함)
     * @param to          재기동 완료 시각 (이 시각 "까지" 예정분 포함)
     * @param enabledOnly true 면 "사용" 체크된 작업만
     * @param maxPerJob   ALL 모드에서 작업 하나당 최대 회차 (초 단위 크론 등의 폭주 방지)
     * @param dowMode     크론 요일 숫자 기준
     */
    public static Plan plan(List<BatchJob> jobs, LocalDateTime from, LocalDateTime to, Mode mode,
                            boolean enabledOnly, int maxPerJob, CronExpression.DowMode dowMode) {
        Plan plan = new Plan();
        if (!to.isAfter(from)) {
            plan.warnings.add("종료 시각이 시작 시각보다 이후여야 합니다.");
            return plan;
        }
        for (BatchJob job : jobs) {
            if (enabledOnly && !job.isEnabled()) continue;
            if (job.getCron().isEmpty()) {
                plan.warnings.add("[" + job.getId() + "] 크론이 없어 제외");
                continue;
            }
            CronExpression cron;
            try {
                cron = CronExpression.parse(job.getCron(), dowMode);
            } catch (IllegalArgumentException e) {
                plan.warnings.add("[" + job.getId() + "] 크론 오류로 제외: " + e.getMessage());
                continue;
            }
            // AUTO 는 작업마다 주기를 보고 ALL / LAST_ONLY 중 하나로 결정
            Mode m = mode;
            if (m == Mode.AUTO) {
                m = cron.approxIntervalSeconds(from) >= 23 * 3600 ? Mode.ALL : Mode.LAST_ONLY;
            }
            if (m == Mode.LAST_ONLY) {
                LocalDateTime last = cron.lastFireBetween(from, to);
                if (last != null) plan.items.add(new RunItem(job, last, RunItem.SOURCE_RECOVERY));
            } else {
                List<LocalDateTime> fires = cron.firesBetween(from, to, maxPerJob);
                if (fires.size() > maxPerJob) {   // firesBetween 은 초과 시 maxPerJob+1 개를 돌려준다
                    fires = fires.subList(0, maxPerJob);
                    plan.warnings.add("[" + job.getId() + "] 회차가 " + maxPerJob + "건을 넘어 앞부분 " + maxPerJob + "건만 포함 (설정에서 변경 가능)");
                }
                for (LocalDateTime t : fires) plan.items.add(new RunItem(job, t, RunItem.SOURCE_RECOVERY));
            }
        }
        // 예정 시각 순 → 같은 시각이면 작업 목록 순서
        final List<BatchJob> order = jobs;
        plan.items.sort(Comparator.<RunItem, LocalDateTime>comparing(i -> i.baseTime)
                .thenComparingInt(i -> order.indexOf(i.job)));
        return plan;
    }
}

package com.batchrunner.core;

import com.batchrunner.model.BatchJob;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 실행 단위 한 건 = (어떤 작업을, 어느 기준 시각으로).
 *
 * <p>같은 작업이라도 기준 시각이 다르면 다른 RunItem 이다.
 * 예) 일배치 CMPN0011 을 4/2 01:00 회차, 4/3 01:00 회차로 두 번 복구하면 RunItem 2개.
 * 기준 시각은 {{date-1d:yyyyMMdd}} 같은 날짜 변수 치환에 쓰인다.
 *
 * <p>상태 흐름:
 * <pre>
 *   READY ──submit──▶ QUEUED ──▶ RUNNING ──▶ SUCCESS / FAILED
 *     │                  │                         ▲
 *     └(선택 해제=제외)    └─▶ CANCELLED(중지) / SKIPPED(앞 작업 실패로 건너뜀)
 * </pre>
 * 여러 스레드(작업자/화면)에서 읽으므로 변경되는 필드는 volatile 이다.
 */
public class RunItem {
    public enum Status { READY, QUEUED, RUNNING, SUCCESS, FAILED, SKIPPED, CANCELLED }

    public static final String SOURCE_MANUAL = "수동";
    public static final String SOURCE_RECOVERY = "복구";
    public static final String SOURCE_SCHEDULE = "스케줄";
    /** 특정 일시 한 번 실행 (예약) */
    public static final String SOURCE_RESERVATION = "예약";

    public final BatchJob job;
    /** 변수 치환 기준 시각. 복구/스케줄 실행이면 원래 예정 시각. */
    public final LocalDateTime baseTime;
    /** 실행 경로: 수동 / 복구 / 스케줄 (로그·화면 표시용) */
    public final String source;
    /** 복구 계획 화면의 체크박스. false 면 submit 시 제외 */
    public boolean selected = true;
    /** 함께 제출된 묶음 번호 (실패 시 중단 옵션의 범위) */
    public volatile long groupId;
    public volatile Status status = Status.READY;
    /** 실행 결과 (실행 전에는 null) */
    public volatile ExecutionResult result;
    /** 대기열 등록 시각 */
    public volatile LocalDateTime queuedAt;
    /** 실제 실행 시작 시각 */
    public volatile LocalDateTime startedAt;
    /** 결과 이외의 사유 (예: "사용자 중지", "앞선 작업 실패로 건너뜀") */
    public volatile String note = "";

    public RunItem(BatchJob job, LocalDateTime baseTime, String source) {
        this.job = job;
        this.baseTime = baseTime;
        this.source = source;
    }

    /** 더 이상 상태가 바뀌지 않는 종료 상태인지 */
    public boolean isFinished() {
        return status == Status.SUCCESS || status == Status.FAILED || status == Status.SKIPPED || status == Status.CANCELLED;
    }

    /**
     * 표의 "상태" 열 표시. 진행 중이면 경과 시간을 붙인다. 예) "진행 중 (1분 05초)".
     * 화면이 1초마다 다시 그려 경과 시간이 올라간다.
     */
    public String statusText() {
        LocalDateTime s = startedAt;
        if (status == Status.RUNNING && s != null) {
            return statusLabel() + " (" + elapsedText(Duration.between(s, LocalDateTime.now()).getSeconds()) + ")";
        }
        return statusLabel();
    }

    /** 65 → "1분 05초", 7 → "7초" */
    public static String elapsedText(long sec) {
        if (sec < 0) sec = 0;
        if (sec < 60) return sec + "초";
        if (sec < 3600) return String.format("%d분 %02d초", sec / 60, sec % 60);
        return String.format("%d시간 %02d분", sec / 3600, (sec % 3600) / 60);
    }

    /** 화면 표시용 한글 상태명 (표의 색상 렌더러가 이 문자열로 색을 정한다) */
    public String statusLabel() {
        switch (status) {
            case QUEUED: return "대기 중";
            case RUNNING: return "진행 중";
            case SUCCESS: return "성공";
            case FAILED: return "실패";
            case SKIPPED: return "건너뜀";
            case CANCELLED: return "중지";
            default: return selected ? "대기" : "제외";
        }
    }
}

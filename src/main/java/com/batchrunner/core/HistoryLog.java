package com.batchrunner.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 실행 이력을 logs/ 폴더에 일자별 텍스트 파일로 남긴다. (프로그램을 껐다 켜도 이력 확인 가능)
 * <pre>
 *   logs/history-yyyyMMdd.log  한 줄 요약 (탭 구분: 실행시각, 구분, 작업ID, 기준시각, 결과, HTTP, 소요, 메시지)
 *                              → 엑셀로 열어 필터링하기 좋다
 *   logs/detail-yyyyMMdd.log   요청/응답 원문 전체
 * </pre>
 * 여러 스레드에서 동시에 쓰지 않도록 write 는 synchronized.
 */
public final class HistoryLog {
    public static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final Path dir;

    public HistoryLog(Path dir) {
        this.dir = dir;
    }

    public Path getDir() { return dir; }

    /** 실행이 끝난 항목 하나를 요약/상세 로그에 추가 (파일 쓰기 실패는 실행 결과에 영향 주지 않음) */
    public synchronized void write(RunItem item) {
        ExecutionResult r = item.result;
        if (r == null) return;
        LocalDateTime now = LocalDateTime.now();
        StringBuilder line = new StringBuilder();
        line.append(now.format(TS)).append('\t')
                .append(item.source).append('\t')
                .append(item.job.getId()).append('\t')
                .append("기준=").append(item.baseTime.format(TS)).append('\t')
                .append(r.success ? "SUCCESS" : "FAIL").append('\t')
                .append("HTTP=").append(r.statusCode).append('\t')
                .append(r.elapsedMs).append("ms").append('\t')
                .append(r.judgement.replace('\t', ' ')).append('\t')       // 판정 내용 (성공/실패 근거)
                .append(r.shortMessage().replace('\t', ' ')).append(System.lineSeparator());
        StringBuilder detail = new StringBuilder();
        detail.append("##### ").append(now.format(TS)).append(' ').append(item.job.getId())
                .append(" (기준 ").append(item.baseTime.format(TS)).append(", ").append(item.source).append(")")
                .append(System.lineSeparator()).append(r.detail()).append(System.lineSeparator()).append(System.lineSeparator());
        try {
            Files.createDirectories(dir);
            String day = now.format(DAY);
            Files.write(dir.resolve("history-" + day + ".log"), line.toString().getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            Files.write(dir.resolve("detail-" + day + ".log"), detail.toString().getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("로그 기록 실패: " + e.getMessage());
        }
    }
}

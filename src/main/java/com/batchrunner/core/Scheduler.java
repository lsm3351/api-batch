package com.batchrunner.core;

import com.batchrunner.model.AppConfig;
import com.batchrunner.model.BatchJob;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 내장 크론 스케줄러.
 *
 * <h3>동작</h3>
 * <ol>
 *   <li>1초마다(매 초 정각에 맞춰) {@link #tick} 을 호출한다.</li>
 *   <li>대상 = "사용" + "스케줄" 이 모두 체크되고 크론이 올바른 작업.</li>
 *   <li>작업별 다음 실행 시각(nextFire)을 기억해 두고, 현재 시각이 그 시각에 도달하면
 *       {@link RunItem}(기준 시각 = 예정 시각)을 만들어 {@link BatchRunner} 대기열에 넣는다.
 *       → 실제 호출은 다른 실행들과 함께 <b>순차적으로</b> 처리된다.</li>
 *   <li>다음 실행 시각을 다시 계산한다.</li>
 *   <li><b>한 번 실행 예약</b>: 작업의 예약 일시(reservations)가 되면 한 번 대기열에 넣고 예약 목록에서 지운다.
 *       "스케줄" 체크와 관계없이 "사용" 작업이면 실행된다. 스케줄러가 꺼져 있는 동안 지나간 예약은
 *       실행하지 않고 남겨 둔다 (화면에 '지남'으로 표시, 필요하면 수동 실행).</li>
 * </ol>
 *
 * <h3>예외 상황 처리</h3>
 * <ul>
 *   <li><b>PC 절전/일시정지</b>로 여러 회차를 놓친 경우: 마지막 회차 1번만 실행하고 이후 정상 진행
 *       (놓친 회차 전체가 필요하면 "누락 배치 복구" 기능 사용).</li>
 *   <li><b>이전 회차가 아직 대기/실행 중</b>: 설정 "이전 회차가 대기/실행 중이면 건너뛰기"가 켜져 있으면
 *       이번 회차는 건너뛴다 (5분 배치가 6분 걸리는 경우 등 대기열이 계속 쌓이는 것을 방지).</li>
 *   <li><b>실행 중 크론 변경</b>: 바뀐 크론으로 다음 실행 시각을 다시 계산한다.</li>
 * </ul>
 *
 * <p>※ 서버 쪽 스케줄러도 같은 배치를 돌리고 있다면 중복 실행된다.
 * 서버 장애로 서버 스케줄이 멈춘 동안에만 켜거나, 서버에 스케줄이 없는 배치에만 사용할 것.
 */
public final class Scheduler {
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AppConfig config;
    private final BatchRunner runner;
    /** 설정 변경이 바로 반영되도록 요일 기준을 매번 조회 */
    private final Supplier<CronExpression.DowMode> dowMode;
    /** 작업 → 다음 실행 시각. 작업 객체 동일성(==) 기준이라 ID 를 바꿔도 유지된다. */
    private final Map<BatchJob, LocalDateTime> nextFire = Collections.synchronizedMap(new IdentityHashMap<>());
    /** nextFire 를 계산할 때 사용한 크론 문자열 (크론 변경 감지용). "ERR" = 오류 로그를 이미 남김 */
    private final Map<BatchJob, String> cronOfNext = Collections.synchronizedMap(new IdentityHashMap<>());
    private final CopyOnWriteArrayList<Consumer<String>> logListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Runnable> stateListeners = new CopyOnWriteArrayList<>();
    /** 예약 실행으로 작업의 예약 목록이 바뀌었을 때 (설정 저장용). 스케줄러 스레드에서 호출된다. */
    private final CopyOnWriteArrayList<Runnable> reservationListeners = new CopyOnWriteArrayList<>();
    private volatile Thread thread;
    private volatile boolean running;
    private volatile LocalDateTime startedAt;

    public Scheduler(AppConfig config, BatchRunner runner, Supplier<CronExpression.DowMode> dowMode) {
        this.config = config;
        this.runner = runner;
        this.dowMode = dowMode;
    }

    /** 스케줄러 로그 한 줄(시각 포함)을 받는 리스너. 스케줄러 스레드에서 호출된다. */
    public void onLog(Consumer<String> c) { logListeners.add(c); }
    /** 시작/정지 상태 변경 리스너 */
    public void onStateChange(Runnable r) { stateListeners.add(r); }
    public void onReservationsChanged(Runnable r) { reservationListeners.add(r); }
    public boolean isRunning() { return running; }
    public LocalDateTime getStartedAt() { return startedAt; }

    /** 스케줄러 시작. 시작 시점 이후의 회차부터 실행한다 (과거 회차는 실행하지 않음). */
    public synchronized void start() {
        if (running) return;
        running = true;
        startedAt = LocalDateTime.now();
        nextFire.clear();
        cronOfNext.clear();
        thread = new Thread(this::loop, "batch-scheduler");
        thread.setDaemon(true);
        thread.start();
        log("스케줄러 시작 (대상 " + scheduledCount() + "건)");
        for (Runnable r : stateListeners) r.run();
    }

    /** 스케줄러 정지. 이미 대기열에 들어간 실행은 취소하지 않는다. */
    public synchronized void stop() {
        if (!running) return;
        running = false;
        Thread t = thread;
        if (t != null) t.interrupt();
        thread = null;
        log("스케줄러 정지");
        for (Runnable r : stateListeners) r.run();
    }

    /** 스케줄 대상 작업 수 (크론 스케줄 + 앞으로 실행할 예약이 있는 작업) */
    public int scheduledCount() {
        int n = 0;
        LocalDateTime now = LocalDateTime.now();
        for (BatchJob j : config.getJobs()) {
            if (j.isEnabled() && (j.isScheduleEnabled() || j.nextReservation(now) != null)) n++;
        }
        return n;
    }

    /** 앞으로 실행할 예약 건수 (사용 작업 기준) */
    public int reservationCount() {
        int n = 0;
        LocalDateTime now = LocalDateTime.now();
        for (BatchJob j : config.getJobs()) {
            if (!j.isEnabled()) continue;
            for (String r : j.getReservations()) {
                LocalDateTime t = BatchJob.parseReservation(r);
                if (t != null && t.isAfter(now)) n++;
            }
        }
        return n;
    }

    /** 화면 표시용: 작업의 다음 스케줄 실행 시각 (스케줄러 정지 또는 대상 아님 → null) */
    public LocalDateTime getNextFire(BatchJob job) {
        return running ? nextFire.get(job) : null;
    }

    /** 스케줄러 스레드: 매 초 정각 직후에 깨어나 tick 실행 */
    private void loop() {
        while (running) {
            try {
                tick(LocalDateTime.now());
                long ms = 1000 - (System.currentTimeMillis() % 1000);   // 다음 초 경계까지 남은 시간
                Thread.sleep(Math.max(50, ms));
            } catch (InterruptedException e) {
                if (!running) break;
            } catch (Throwable t) {
                log("스케줄러 오류: " + t);   // 한 번의 오류로 스케줄러가 죽지 않도록
            }
        }
    }

    /** 한 번의 점검: 실행 시각이 된 작업을 대기열에 넣는다. (테스트를 위해 package-private) */
    void tick(LocalDateTime now) {
        for (BatchJob job : config.getJobs().toArray(new BatchJob[0])) {
            checkReservations(job, now);
            // 대상이 아니게 된 작업은 기억해 둔 다음 실행 시각을 지운다
            if (!job.isEnabled() || !job.isScheduleEnabled() || job.getCron().isEmpty()) {
                nextFire.remove(job);
                continue;
            }
            CronExpression cron;
            try {
                cron = CronExpression.parse(job.getCron(), dowMode.get());
            } catch (IllegalArgumentException e) {
                // 같은 오류를 매초 로그에 쓰지 않도록 한 번만 기록
                if (!"ERR".equals(cronOfNext.get(job))) log("[" + job.getId() + "] 크론 오류로 스케줄 제외: " + e.getMessage());
                cronOfNext.put(job, "ERR");
                nextFire.remove(job);
                continue;
            }
            LocalDateTime next = nextFire.get(job);
            // 처음 보는 작업이거나 크론이 바뀌었으면 "지금 이후" 첫 실행 시각을 계산
            if (next == null || !job.getCron().equals(cronOfNext.get(job))) {
                next = cron.next(now);
                cronOfNext.put(job, job.getCron());
                if (next == null) { nextFire.remove(job); continue; }
                nextFire.put(job, next);
            }
            if (!now.isBefore(next)) {
                // 실행 시각 도달. 절전 등으로 여러 회차를 지나쳤으면 그중 마지막 회차로 실행
                LocalDateTime fire = cron.lastFireBetween(next.minusNanos(1), now);
                if (fire == null) fire = next;
                if (fire.isAfter(next)) log("[" + job.getId() + "] " + next.format(TS) + " ~ " + fire.format(TS) + " 사이 회차를 놓쳐 마지막 회차만 실행");
                if (config.getSettings().skipIfAlreadyQueued && runner.isQueuedOrRunning(job)) {
                    log("[" + job.getId() + "] " + fire.format(TS) + " 회차 건너뜀 - 이전 실행이 아직 대기/실행 중");
                } else {
                    runner.submit(Collections.singletonList(new RunItem(job, fire, RunItem.SOURCE_SCHEDULE)));
                    log("[" + job.getId() + "] " + fire.format(TS) + " 회차 대기열 등록");
                }
                // 다음 회차 예약
                LocalDateTime n2 = cron.next(now);
                if (n2 == null) nextFire.remove(job); else nextFire.put(job, n2);
            }
        }
    }

    /**
     * 예약 일시가 된 작업을 대기열에 넣고 예약 목록에서 지운다.
     * 스케줄러가 시작되기 전(꺼져 있던 동안)에 지난 예약은 건드리지 않는다.
     */
    private void checkReservations(BatchJob job, LocalDateTime now) {
        if (job.getReservations().isEmpty()) return;
        LocalDateTime from = startedAt == null ? null : startedAt.withSecond(0).withNano(0);
        boolean changed = false;
        for (String r : job.getReservations()) {
            LocalDateTime t = BatchJob.parseReservation(r);
            if (t == null || t.isAfter(now)) continue;
            if (from != null && t.isBefore(from)) continue;   // 꺼져 있던 동안 지난 예약
            job.getReservations().remove(r);
            changed = true;
            if (!job.isEnabled()) {
                log("[" + job.getId() + "] " + r + " 예약 실행 안 함 - 사용 해제된 작업 (예약 삭제)");
                continue;
            }
            runner.submit(Collections.singletonList(new RunItem(job, t, RunItem.SOURCE_RESERVATION)));
            log("[" + job.getId() + "] " + r + " 예약 실행 - 대기열 등록");
        }
        if (changed) for (Runnable l : reservationListeners) l.run();
    }

    private void log(String msg) {
        String line = LocalDateTime.now().format(TS) + "  " + msg;
        for (Consumer<String> c : logListeners) c.accept(line);
    }
}

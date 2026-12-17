package com.batchrunner.core;

import com.batchrunner.model.AppConfig;
import com.batchrunner.model.BatchJob;

import java.net.HttpURLConnection;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 순차 실행 대기열 (프로그램 전체에 하나).
 *
 * <h3>동작</h3>
 * <pre>
 *   [수동 실행] ─┐
 *   [누락 복구] ─┼─▶ submit() ─▶ queue(FIFO) ─▶ 작업자 스레드 1개 ─▶ HttpExecutor ─▶ 서버
 *   [스케줄러 ] ─┘                                   │
 *                                                     └─▶ Listener (화면 갱신, 로그)
 * </pre>
 * <ul>
 *   <li>작업자 스레드가 하나뿐이므로 <b>항상 한 번에 한 작업만</b> 실행된다 (배치 간 선후관계/서버 부하 보호).</li>
 *   <li>submit 한 순서 그대로 실행된다. 복구 계획은 예정 시각 순으로 정렬되어 들어온다.</li>
 *   <li>한 번의 submit 으로 들어온 항목들은 같은 groupId(묶음)를 가진다.
 *       "실패 시 중단" 옵션은 이 묶음의 나머지만 건너뛰고, 다른 묶음(예: 스케줄 실행)은 영향받지 않는다.</li>
 *   <li>항목 사이에는 설정의 "작업 간 대기(ms)" 만큼 쉰다.</li>
 *   <li>실패하면 "재시도 횟수" 만큼 "재시도 대기(초)" 후 다시 호출한다.</li>
 * </ul>
 *
 * <h3>스레드 안전</h3>
 * submit/cancel 은 화면 스레드·스케줄러 스레드에서 호출되고, 실행은 작업자 스레드에서 일어난다.
 * 대기열은 LinkedBlockingDeque, 리스너 목록은 CopyOnWriteArrayList, 공유 상태는 volatile 로 처리한다.
 * Listener 콜백은 <b>작업자 스레드</b>에서 호출되므로 화면 갱신은 호출 측에서 EDT 로 넘겨야 한다 (AppContext 참고).
 */
public final class BatchRunner {

    /** 실행 이벤트 수신자. 필요한 메서드만 구현하면 된다. */
    public interface Listener {
        /** 항목들이 대기열에 들어감 */
        default void onQueued(List<RunItem> items) { }
        /** 항목 실행 시작 */
        default void onItemStart(RunItem item) { }
        /** 항목 종료 (성공/실패/건너뜀/중지 모두) */
        default void onItemFinish(RunItem item) { }
        /** 재시도·중단 등 참고 메시지 */
        default void onLog(String message) { }
        /** 대기열이 비었을 때 */
        default void onIdle() { }
    }

    private final AppConfig config;
    private final HistoryLog history;
    private final LinkedBlockingDeque<RunItem> queue = new LinkedBlockingDeque<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    /** submit 묶음 번호 발급기 */
    private final AtomicLong groupSeq = new AtomicLong();
    private final Object lock = new Object();

    /** 현재 실행 중인 항목 (없으면 null) */
    private volatile RunItem current;
    /** 사용자가 중지를 눌렀는지 (현재 항목의 재시도도 멈춘다) */
    private volatile boolean cancelCurrent;
    /** 실행 중인 HTTP 연결. 중지 시 disconnect() 로 블로킹 읽기를 끊는다. */
    private volatile HttpURLConnection currentConn;
    /** 작업자 스레드 (처음 submit 할 때 생성, 데몬 스레드라 프로그램 종료를 막지 않음) */
    private Thread worker;

    public BatchRunner(AppConfig config, HistoryLog history) {
        this.config = config;
        this.history = history;
    }

    public void addListener(Listener l) { listeners.add(l); }

    public RunItem getCurrent() { return current; }
    public int queuedCount() { return queue.size(); }
    public boolean isBusy() { return current != null || !queue.isEmpty(); }

    /** 같은 작업이 대기열에 있거나 실행 중인지 (스케줄러의 중복 실행 방지에 사용) */
    public boolean isQueuedOrRunning(BatchJob job) {
        RunItem c = current;
        if (c != null && c.job == job) return true;
        for (RunItem i : queue) if (i.job == job) return true;
        return false;
    }

    /**
     * 선택된(selected) 항목을 대기열 뒤에 순서대로 추가한다.
     * 이미 대기열/실행 중인 항목은 중복으로 넣지 않는다.
     *
     * @return 실제로 추가된 항목
     */
    public List<RunItem> submit(List<RunItem> items) {
        long gid = groupSeq.incrementAndGet();
        List<RunItem> added = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        synchronized (lock) {
            for (RunItem i : items) {
                if (!i.selected || i.status == RunItem.Status.QUEUED || i.status == RunItem.Status.RUNNING) continue;
                // 재실행되는 항목일 수 있으므로 이전 결과를 지운다
                i.groupId = gid;
                i.status = RunItem.Status.QUEUED;
                i.result = null;
                i.note = "";
                i.queuedAt = now;
                added.add(i);
            }
            queue.addAll(added);
            ensureWorker();
        }
        if (!added.isEmpty()) for (Listener l : listeners) l.onQueued(added);
        return added;
    }

    /** 대기 중인 항목을 모두 취소하고, 실행 중인 항목도 중단시킨다. */
    public void cancelAll() {
        List<RunItem> removed = new ArrayList<>();
        queue.drainTo(removed);
        for (RunItem i : removed) {
            i.status = RunItem.Status.CANCELLED;
            i.note = "사용자 중지";
            for (Listener l : listeners) l.onItemFinish(i);
        }
        cancelCurrent = true;
        Thread w = worker;
        if (w != null && current != null) w.interrupt();   // 재시도 대기(sleep) 중이면 깨움
        HttpURLConnection c = currentConn;
        if (c != null) c.disconnect();                      // 응답 대기 중이면 소켓을 끊어 즉시 반환
        log("실행 중지 요청 - 대기 " + removed.size() + "건 취소");
    }

    /** 대기열에서 특정 항목 하나 제거 (이미 실행 중이면 false) */
    public boolean remove(RunItem item) {
        if (queue.remove(item)) {
            item.status = RunItem.Status.CANCELLED;
            item.note = "대기열에서 제거";
            for (Listener l : listeners) l.onItemFinish(item);
            return true;
        }
        return false;
    }

    /** 작업자 스레드가 없거나 죽었으면 새로 띄운다 */
    private void ensureWorker() {
        if (worker != null && worker.isAlive()) return;
        worker = new Thread(this::loop, "batch-runner");
        worker.setDaemon(true);
        worker.start();
    }

    /** 작업자 스레드 본체: 대기열에서 하나씩 꺼내 실행하는 무한 루프 */
    private void loop() {
        while (true) {
            RunItem item;
            try {
                item = queue.take();   // 비어 있으면 여기서 대기
            } catch (InterruptedException e) {
                continue; // 대기 중 인터럽트(중지 버튼)는 무시하고 계속 대기
            }
            Thread.interrupted();      // 이전 중지 요청으로 남은 인터럽트 플래그 정리
            cancelCurrent = false;
            current = item;
            try {
                runOne(item);
            } catch (Throwable t) {
                log("실행 중 예외: " + t);
            } finally {
                current = null;
                Thread.interrupted();
            }
            AppConfig.Settings st = config.getSettings();
            if (item.status == RunItem.Status.FAILED && st.stopOnFailure) {
                skipGroup(item.groupId);
            }
            if (queue.isEmpty()) {
                for (Listener l : listeners) l.onIdle();
            } else if (st.delayBetweenMs > 0) {
                try { Thread.sleep(st.delayBetweenMs); } catch (InterruptedException ignored) { }
            }
        }
    }

    /** "실패 시 중단": 같은 묶음(groupId)의 남은 대기 항목을 건너뜀 처리 */
    private void skipGroup(long gid) {
        int n = 0;
        for (Iterator<RunItem> it = queue.iterator(); it.hasNext(); ) {
            RunItem i = it.next();
            if (i.groupId == gid) {
                it.remove();
                i.status = RunItem.Status.SKIPPED;
                i.note = "앞선 작업 실패로 건너뜀";
                for (Listener l : listeners) l.onItemFinish(i);
                n++;
            }
        }
        if (n > 0) log("실패 시 중단 옵션: 같은 묶음의 남은 " + n + "건을 건너뜀");
    }

    /** 항목 하나 실행 (재시도 포함) + 결과 기록 */
    private void runOne(RunItem item) {
        AppConfig.Settings st = config.getSettings();
        item.status = RunItem.Status.RUNNING;
        item.startedAt = LocalDateTime.now();
        for (Listener l : listeners) l.onItemStart(item);

        ExecutionResult r;
        int attempts = 0;
        while (true) {
            attempts++;
            r = HttpExecutor.execute(item.job, config, item.baseTime, c -> currentConn = c);
            currentConn = null;
            if (r.success || cancelCurrent || attempts > st.retryCount) break;
            log("[" + item.job.getId() + "] 실패(" + r.error + ") → " + st.retryDelaySec + "초 후 재시도 " + attempts + "/" + st.retryCount);
            try {
                Thread.sleep(st.retryDelaySec * 1000L);
            } catch (InterruptedException e) {
                break;   // 재시도 대기 중 중지 요청
            }
        }
        r.attempts = attempts;
        item.result = r;
        if (r.success) item.status = RunItem.Status.SUCCESS;
        else if (cancelCurrent) { item.status = RunItem.Status.CANCELLED; item.note = "사용자 중지"; }
        else item.status = RunItem.Status.FAILED;

        // 작업 목록 화면의 "최근 실행/결과" 열에 표시되고 설정 파일에도 저장된다
        item.job.setLastRunAt(item.startedAt.format(HistoryLog.TS));
        item.job.setLastResult(item.statusLabel());
        item.job.setLastJudgement(item.status == RunItem.Status.CANCELLED ? item.note : r.judgement);
        if (history != null) history.write(item);   // logs/history-*.log, detail-*.log
        for (Listener l : listeners) l.onItemFinish(item);
    }

    private void log(String msg) {
        for (Listener l : listeners) l.onLog(msg);
    }

    /**
     * CLI 용 동기 실행: 대기열/작업자 스레드를 거치지 않고 현재 스레드에서 순서대로 실행한다.
     * "실패 시 중단" 옵션이 켜져 있으면 첫 실패 이후는 건너뛴다.
     *
     * @return [성공 수, 실패 수, 건너뜀 수]
     */
    public int[] runBlocking(List<RunItem> items, Listener listener) {
        addListener(listener);
        int ok = 0, fail = 0, skip = 0;
        boolean stop = false;
        AppConfig.Settings st = config.getSettings();
        try {
            for (int idx = 0; idx < items.size(); idx++) {
                RunItem item = items.get(idx);
                if (!item.selected) continue;
                if (stop) {
                    item.status = RunItem.Status.SKIPPED;
                    skip++;
                    listener.onItemFinish(item);
                    continue;
                }
                cancelCurrent = false;
                runOne(item);
                if (item.status == RunItem.Status.SUCCESS) ok++;
                else {
                    fail++;
                    if (st.stopOnFailure) stop = true;
                }
                if (idx < items.size() - 1 && st.delayBetweenMs > 0 && !stop) {
                    try { Thread.sleep(st.delayBetweenMs); } catch (InterruptedException e) { break; }
                }
            }
        } finally {
            listeners.remove(listener);
        }
        return new int[]{ok, fail, skip};
    }
}

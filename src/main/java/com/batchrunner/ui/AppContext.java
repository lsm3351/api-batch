package com.batchrunner.ui;

import com.batchrunner.core.BatchRunner;
import com.batchrunner.core.CronExpression;
import com.batchrunner.core.HistoryLog;
import com.batchrunner.core.RunItem;
import com.batchrunner.core.Scheduler;
import com.batchrunner.model.AppConfig;
import com.batchrunner.store.ConfigStore;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;

/**
 * 화면들이 공유하는 상태와 이벤트 허브.
 *
 * <ul>
 *   <li>config / store : 설정 객체와 저장소. 화면에서 값을 바꾸면 save() 또는 fireJobsChanged() 로 저장</li>
 *   <li>runner        : 순차 실행 대기열 (모든 탭이 같은 대기열을 공유)</li>
 *   <li>scheduler     : 내장 스케줄러</li>
 * </ul>
 *
 * <h3>스레드 규칙</h3>
 * Swing 화면은 EDT(이벤트 디스패치 스레드)에서만 고쳐야 한다. BatchRunner 이벤트는 작업자 스레드에서
 * 오므로, 여기서 SwingUtilities.invokeLater 로 EDT 로 넘긴 뒤 {@link RunListener} 들에게 전달한다.
 * 따라서 RunListener 구현에서는 마음 놓고 화면을 갱신해도 된다.
 */
public final class AppContext {
    public final ConfigStore store;
    public final AppConfig config;
    public final HistoryLog history;
    public final BatchRunner runner;
    public final Scheduler scheduler;

    private final List<Runnable> jobsChangedListeners = new ArrayList<>();
    private final List<RunListener> runListeners = new ArrayList<>();

    /** EDT(화면 스레드)에서 호출되는 실행 이벤트 */
    public interface RunListener {
        default void queued(List<RunItem> items) { }
        default void changed(RunItem item) { }
        default void log(String msg) { }
    }

    public AppContext(ConfigStore store, AppConfig config) {
        this.store = store;
        this.config = config;
        this.history = new HistoryLog(store.getLogDir());
        this.runner = new BatchRunner(config, history);
        this.scheduler = new Scheduler(config, runner, this::dowMode);
        // 예약 실행으로 예약 목록이 줄면 저장 + 화면 갱신
        scheduler.onReservationsChanged(() -> SwingUtilities.invokeLater(this::fireJobsChanged));
        runner.addListener(new BatchRunner.Listener() {
            @Override public void onQueued(List<RunItem> items) {
                List<RunItem> copy = new ArrayList<>(items);
                SwingUtilities.invokeLater(() -> { for (RunListener l : runListeners) l.queued(copy); });
            }
            @Override public void onItemStart(RunItem item) { changed(item); }
            @Override public void onItemFinish(RunItem item) {
                changed(item);
                if (item.result != null) SwingUtilities.invokeLater(AppContext.this::saveQuietly); // 최근 실행 결과 저장
            }
            @Override public void onLog(String m) { SwingUtilities.invokeLater(() -> { for (RunListener l : runListeners) l.log(m); }); }
            @Override public void onIdle() { SwingUtilities.invokeLater(() -> { for (RunListener l : runListeners) l.changed(null); }); }
            private void changed(RunItem item) {
                SwingUtilities.invokeLater(() -> { for (RunListener l : runListeners) l.changed(item); });
            }
        });
    }

    public CronExpression.DowMode dowMode() {
        return "SPRING".equalsIgnoreCase(config.getSettings().dowMode) ? CronExpression.DowMode.SPRING : CronExpression.DowMode.QUARTZ;
    }

    public void save() {
        try {
            store.save(config);
        } catch (Exception e) {
            Ui.error(null, "설정 저장 실패: " + e.getMessage());
        }
    }

    private void saveQuietly() {
        try {
            store.save(config);
        } catch (Exception ignored) {
            // 실행 결과 저장 실패는 무시 (로그 파일에는 남아 있음)
        }
    }

    public void onJobsChanged(Runnable r) { jobsChangedListeners.add(r); }

    /** 작업 목록이 바뀌었을 때: 저장 + 화면 갱신 */
    public void fireJobsChanged() {
        save();
        for (Runnable r : jobsChangedListeners) r.run();
    }

    public void addRunListener(RunListener l) { runListeners.add(l); }
}

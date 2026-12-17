package com.batchrunner.ui;

import com.batchrunner.core.RunItem;

import javax.swing.BorderFactory;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

/**
 * 메인 창: 6개 탭 + 하단 상태바(현재 실행 작업, 대기열 건수, 스케줄러 상태).
 * <pre>
 *   배치 작업 | 누락 배치 복구 | 실행 현황 | 스케줄러 | 환경 변수 · 공통 헤더 | 설정
 * </pre>
 * 창을 닫을 때 실행 중인 작업이나 스케줄러가 있으면 확인을 받는다
 * (프로그램이 종료되면 대기열과 스케줄러도 멈추기 때문).
 */
public class MainFrame extends JFrame {

    private final AppContext ctx;
    private final JLabel statusLeft = new JLabel();
    private final JLabel statusRight = new JLabel();

    public MainFrame(AppContext ctx) {
        super("Batch Runner - 배치 수동/누락 실행 · 스케줄러");
        this.ctx = ctx;
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setSize(1440, 860);
        setLocationRelativeTo(null);

        JTabbedPane tabs = new JTabbedPane();
        JobsPanel jobs = new JobsPanel(ctx);
        RecoveryPanel recovery = new RecoveryPanel(ctx);
        QueuePanel queue = new QueuePanel(ctx);
        SchedulerPanel scheduler = new SchedulerPanel(ctx);
        tabs.addTab("  배치 작업  ", jobs);
        tabs.addTab("  누락 배치 복구  ", recovery);
        tabs.addTab("  실행 현황  ", queue);
        tabs.addTab("  스케줄러  ", scheduler);
        tabs.addTab("  환경 변수 · 공통 헤더  ", new EnvironmentPanel(ctx));
        tabs.addTab("  설정  ", new SettingsPanel(ctx));
        jobs.setShowQueue(() -> tabs.setSelectedComponent(queue));

        JPanel status = new JPanel(new BorderLayout());
        status.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(0xCCCCCC)),
                BorderFactory.createEmptyBorder(3, 8, 3, 8)));
        status.add(statusLeft, BorderLayout.WEST);
        status.add(statusRight, BorderLayout.EAST);

        getContentPane().add(tabs, BorderLayout.CENTER);
        getContentPane().add(status, BorderLayout.SOUTH);

        new Timer(500, e -> updateStatus()).start();
        updateStatus();

        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                String warn = "";
                if (ctx.runner.isBusy()) warn += "\n- 실행 중/대기 중인 작업이 있습니다. 종료하면 중단됩니다.";
                if (ctx.scheduler.isRunning()) warn += "\n- 스케줄러가 실행 중입니다. 종료하면 자동 실행이 멈춥니다.";
                if (!warn.isEmpty() && !Ui.confirm(MainFrame.this, "프로그램을 종료할까요?" + warn)) return;
                ctx.save();
                dispose();
                System.exit(0);
            }
        });
    }

    private void updateStatus() {
        RunItem cur = ctx.runner.getCurrent();
        String run = cur != null ? "▶ 진행 중: " + cur.job.getId() + " (기준 " + cur.baseTime.format(Ui.SECOND) + ")" : "대기 중인 실행 없음";
        statusLeft.setText(run + "   |   대기열 " + ctx.runner.queuedCount() + "건");
        statusRight.setText((ctx.scheduler.isRunning() ? "● 스케줄러 실행 중 (" + ctx.scheduler.scheduledCount() + "개 작업)" : "○ 스케줄러 정지")
                + "   |   작업 " + ctx.config.getJobs().size() + "개");
        statusRight.setForeground(ctx.scheduler.isRunning() ? Ui.OK : Ui.MUTED);
    }
}

package com.batchrunner.ui;

import com.batchrunner.model.BatchJob;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * "스케줄러" 탭: 내장 스케줄러 시작/정지, 대상 작업의 다음 실행 시각·남은 시간, 스케줄러 로그.
 *
 * <p>대상 작업은 "배치 작업" 탭에서 [사용]+[스케줄] 을 체크한 작업이다.
 * 스케줄러가 실행 시각에 작업을 대기열에 넣으면 실제 호출 결과는 "실행 현황" 탭에서 볼 수 있다.
 * 1초 타이머로 표를 갱신해 남은 시간이 카운트다운된다.
 */
public class SchedulerPanel extends JPanel {

    private final AppContext ctx;
    private final JLabel state = new JLabel();
    private final JButton toggle = new JButton();
    private final JCheckBox autoStart = new JCheckBox("프로그램 시작 시 스케줄러 자동 시작");
    private final JCheckBox skipDup = new JCheckBox("이전 회차가 대기/실행 중이면 이번 회차 건너뛰기");
    private final JTextArea logArea = new JTextArea();
    private final Model model = new Model();
    private List<BatchJob> rows = new ArrayList<>();

    public SchedulerPanel(AppContext ctx) {
        super(new BorderLayout(4, 4));
        this.ctx = ctx;
        setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        JPanel top = new JPanel(new BorderLayout());
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        state.setFont(state.getFont().deriveFont(Font.BOLD, 15f));
        left.add(state);
        toggle.addActionListener(e -> {
            if (ctx.scheduler.isRunning()) ctx.scheduler.stop();
            else {
                if (ctx.scheduler.scheduledCount() == 0) {
                    Ui.info(this, "스케줄 대상 작업이 없습니다.\n'배치 작업' 탭에서 작업의 [스케줄] 체크박스를 켜거나, 편집창에서 '한 번 실행' 일시를 넣으세요.");
                    return;
                }
                int res = ctx.scheduler.reservationCount();
                if (!Ui.confirm(this, "스케줄러를 시작하면 대상 " + ctx.scheduler.scheduledCount()
                        + "개 작업이 정해진 시각마다 자동 호출됩니다." + (res > 0 ? " (한 번 실행 예약 " + res + "건 포함)" : "")
                        + "\n서버의 스케줄러와 같은 배치가 중복 실행되지 않도록 대상을 확인하세요.\n\n시작할까요?")) return;
                ctx.scheduler.start();
            }
        });
        left.add(toggle);
        top.add(left, BorderLayout.WEST);
        JPanel opts = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        autoStart.setSelected(ctx.config.getSettings().schedulerAutoStart);
        autoStart.addActionListener(e -> { ctx.config.getSettings().schedulerAutoStart = autoStart.isSelected(); ctx.save(); });
        skipDup.setSelected(ctx.config.getSettings().skipIfAlreadyQueued);
        skipDup.addActionListener(e -> { ctx.config.getSettings().skipIfAlreadyQueued = skipDup.isSelected(); ctx.save(); });
        opts.add(skipDup);
        opts.add(autoStart);
        top.add(opts, BorderLayout.EAST);
        add(top, BorderLayout.NORTH);

        JTable table = new JTable(model);
        Ui.setupTable(table);
        Ui.widths(table, 230, 260, 140, 170, 170, 90, 150, 60);
        table.getColumnModel().getColumn(7).setCellRenderer(Ui.statusRenderer());
        JScrollPane tsp = new JScrollPane(table);
        tsp.setBorder(Ui.titled("스케줄 대상 (사용 + 스케줄 체크 또는 한 번 실행 예약이 있는 작업, 다음 실행 순) — 실행은 '실행 현황' 탭의 순차 대기열로 들어갑니다"));
        logArea.setFont(Ui.mono());
        logArea.setEditable(false);
        JScrollPane lsp = new JScrollPane(logArea);
        lsp.setBorder(Ui.titled("스케줄러 로그"));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tsp, lsp);
        split.setResizeWeight(0.6);
        add(split, BorderLayout.CENTER);

        ctx.scheduler.onLog(line -> SwingUtilities.invokeLater(() -> {
            logArea.append(line + "\n");
            if (logArea.getLineCount() > 2000) {
                try { logArea.replaceRange("", 0, logArea.getLineEndOffset(300)); } catch (Exception ignored) { }
            }
            logArea.setCaretPosition(logArea.getDocument().getLength());
        }));
        ctx.scheduler.onStateChange(() -> SwingUtilities.invokeLater(this::refresh));
        ctx.onJobsChanged(this::refresh);
        ctx.addRunListener(new AppContext.RunListener() {
            @Override public void changed(com.batchrunner.core.RunItem item) { model.fireTableDataChanged(); }
        });
        new Timer(1000, e -> refresh()).start();
        refresh();
    }

    private void refresh() {
        boolean on = ctx.scheduler.isRunning();
        state.setText(on ? "● 스케줄러 실행 중" : "○ 스케줄러 정지");
        state.setForeground(on ? Ui.OK : Ui.MUTED);
        toggle.setText(on ? "■ 스케줄러 정지" : "▶ 스케줄러 시작");
        List<BatchJob> list = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (BatchJob j : ctx.config.getJobs()) {
            if (j.isEnabled() && (j.isScheduleEnabled() || j.nextReservation(now) != null)) list.add(j);
        }
        list.sort(Comparator.comparing(j -> {
            LocalDateTime n = next(j);
            return n == null ? LocalDateTime.MAX : n;
        }));
        rows = list;
        model.fireTableDataChanged();
    }

    /** 다음 자동 실행 = 크론 다음 시각(스케줄러 실행 중)과 한 번 실행 예약 중 빠른 것 */
    private LocalDateTime next(BatchJob j) {
        LocalDateTime c = j.isScheduleEnabled() ? ctx.scheduler.getNextFire(j) : null;
        LocalDateTime r = ctx.scheduler.isRunning() ? j.nextReservation(LocalDateTime.now()) : null;
        if (c == null) return r;
        if (r == null) return c;
        return r.isBefore(c) ? r : c;
    }

    private class Model extends AbstractTableModel {
        private final String[] cols = {"작업 ID", "설명", "크론", "실행 일정", "다음 실행", "남은 시간", "최근 실행", "결과"};

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }

        @Override
        public Object getValueAt(int r, int c) {
            BatchJob j = rows.get(r);
            LocalDateTime n = next(j);
            switch (c) {
                case 0: return j.getId();
                case 1: return j.getDescription();
                case 2: return j.getCron();
                case 3: {
                    String d = "";
                    if (j.isScheduleEnabled() && !j.getCron().isEmpty()) {
                        d = com.batchrunner.core.ScheduleText.describe(j.getCron(), ctx.dowMode());
                        if (d == null) {
                            try { d = com.batchrunner.core.CronExpression.parse(j.getCron(), ctx.dowMode()).describeInterval(); }
                            catch (IllegalArgumentException e) { d = "크론 오류"; }
                        }
                    }
                    LocalDateTime nr = j.nextReservation(LocalDateTime.now());
                    if (nr != null) d += (d.isEmpty() ? "" : " · ") + "한 번 " + nr.format(com.batchrunner.core.ScheduleText.DATE_TIME);
                    return d;
                }
                case 4: {
                    if (n == null) return ctx.scheduler.isRunning() ? "-" : "(정지)";
                    boolean once = n.equals(j.nextReservation(LocalDateTime.now()));
                    return n.format(Ui.SECOND) + (once ? " (한 번)" : "");
                }
                case 5: {
                    if (n == null) return "";
                    long s = Math.max(0, Duration.between(LocalDateTime.now(), n).getSeconds());
                    return s >= 3600 ? String.format("%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60) : String.format("%02d:%02d", s / 60, s % 60);
                }
                case 6: return j.getLastRunAt();
                case 7: {
                    com.batchrunner.core.RunItem cur = ctx.runner.getCurrent();
                    if (cur != null && cur.job == j) return cur.statusText();
                    if (ctx.runner.isQueuedOrRunning(j)) return "대기 중";
                    return j.getLastResult();
                }
                default: return "";
            }
        }
    }
}

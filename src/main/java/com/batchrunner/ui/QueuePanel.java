package com.batchrunner.ui;

import com.batchrunner.core.RunItem;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * "실행 현황" 탭: 순차 대기열 + 이번 프로그램 실행 중의 이력 + 요청/응답 상세 + 실행 로그.
 *
 * <ul>
 *   <li>수동/복구/스케줄 실행이 모두 등록 순서대로 쌓인다 (최대 3000행, 넘으면 오래된 완료 항목부터 제거)</li>
 *   <li>행을 선택하면 실제로 보낸 요청(변수 치환 후)과 받은 응답을 아래에 보여준다.
 *       아직 실행 전이면 보낼 요청을 미리 보여준다.</li>
 *   <li>이전 날짜의 이력은 [로그 폴더 열기] → history/detail 로그 파일에서 확인</li>
 * </ul>
 */
public class QueuePanel extends JPanel {
    private static final int MAX_ROWS = 3000;

    private final AppContext ctx;
    private final List<RunItem> rows = new ArrayList<>();
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JTextArea detail = new JTextArea();
    private final JTextArea logArea = new JTextArea();
    private final JLabel summary = new JLabel(" ");

    public QueuePanel(AppContext ctx) {
        super(new BorderLayout(4, 4));
        this.ctx = ctx;
        setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        JPanel top = new JPanel(new BorderLayout());
        JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        btns.add(Ui.button("■ 전체 중지 (대기열 비우기)", () -> {
            if (ctx.runner.isBusy() && Ui.confirm(this, "실행 중인 작업을 중단하고 대기 중인 작업을 모두 취소할까요?")) ctx.runner.cancelAll();
        }));
        btns.add(Ui.button("선택 항목 대기열에서 제거", this::removeSelected));
        btns.add(Ui.button("선택 항목 다시 실행", this::rerunSelected));
        btns.add(Ui.button("완료 항목 지우기", this::clearFinished));
        btns.add(Ui.button("로그 폴더 열기", this::openLogs));
        top.add(btns, BorderLayout.WEST);
        top.add(summary, BorderLayout.EAST);
        add(top, BorderLayout.NORTH);

        Ui.setupTable(table);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        Ui.widths(table, 40, 50, 140, 200, 140, 140, 120, 50, 70, 300, 300);
        table.getColumnModel().getColumn(COL_STATUS).setCellRenderer(Ui.statusRenderer());
        // 진행 중 항목의 경과 시간을 1초마다 갱신
        new javax.swing.Timer(1000, e -> {
            RunItem cur = ctx.runner.getCurrent();
            int r = cur == null ? -1 : rows.indexOf(cur);
            if (r >= 0) model.fireTableCellUpdated(r, COL_STATUS);
        }).start();
        table.getSelectionModel().addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) showDetail(); });

        detail.setFont(Ui.mono());
        detail.setEditable(false);
        logArea.setFont(Ui.mono());
        logArea.setEditable(false);
        JSplitPane lower = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, wrap(detail, "요청/응답 상세"), wrap(logArea, "실행 로그"));
        lower.setResizeWeight(0.6);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(table), lower);
        split.setResizeWeight(0.55);
        add(split, BorderLayout.CENTER);

        ctx.addRunListener(new AppContext.RunListener() {
            @Override public void queued(List<RunItem> items) {
                rows.addAll(items);
                trim();
                model.fireTableDataChanged();
                updateSummary();
                log(items.size() + "건 대기열 등록 (" + items.get(0).source + ")");
            }
            @Override public void changed(RunItem item) {
                int r = item == null ? -1 : rows.indexOf(item);
                if (r >= 0) model.fireTableRowsUpdated(r, r); else model.fireTableDataChanged();
                if (item != null && item.status == RunItem.Status.RUNNING) {
                    log("시작  " + item.job.getId() + "  (기준 " + item.baseTime.format(Ui.SECOND) + ", " + item.source + ")");
                    table.scrollRectToVisible(table.getCellRect(r, 0, true));
                } else if (item != null && item.isFinished()) {
                    log(item.statusLabel() + "  " + item.job.getId()
                            + (item.result != null ? "  " + item.result.elapsedMs + "ms  " + item.result.judgement : "")
                            + (item.note.isEmpty() ? "" : "  " + item.note));
                }
                if (item == null) log("대기열 처리 완료");
                updateSummary();
                int sel = table.getSelectedRow();
                if (sel >= 0 && sel < rows.size() && rows.get(sel) == item) showDetail();
            }
            @Override public void log(String msg) { QueuePanel.this.log(msg); }
        });
    }

    private static JScrollPane wrap(JTextArea ta, String title) {
        JScrollPane sp = new JScrollPane(ta);
        sp.setBorder(Ui.titled(title));
        return sp;
    }

    public void log(String msg) {
        logArea.append(java.time.LocalDateTime.now().format(Ui.SECOND) + "  " + msg + "\n");
        if (logArea.getLineCount() > 3000) {
            try { logArea.replaceRange("", 0, logArea.getLineEndOffset(500)); } catch (Exception ignored) { }
        }
        logArea.setCaretPosition(logArea.getDocument().getLength());
    }

    private void trim() {
        Iterator<RunItem> it = rows.iterator();
        while (rows.size() > MAX_ROWS && it.hasNext()) {
            if (it.next().isFinished()) it.remove();
        }
    }

    private List<RunItem> selected() {
        List<RunItem> out = new ArrayList<>();
        for (int r : table.getSelectedRows()) if (r < rows.size()) out.add(rows.get(r));
        return out;
    }

    private void showDetail() {
        List<RunItem> sel = selected();
        if (sel.isEmpty()) { detail.setText(""); return; }
        RunItem i = sel.get(0);
        StringBuilder sb = new StringBuilder();
        sb.append("작업: ").append(i.job.getId()).append("  ").append(i.job.getDescription()).append('\n')
                .append("구분: ").append(i.source).append("   기준 시각: ").append(i.baseTime.format(Ui.SECOND))
                .append("   상태: ").append(i.statusText()).append('\n');
        if (!i.note.isEmpty()) sb.append("비고: ").append(i.note).append('\n');
        sb.append('\n');
        if (i.result != null) sb.append(i.result.detail());
        else sb.append(com.batchrunner.core.HttpExecutor.prepare(i.job, ctx.config, i.baseTime).describe());
        detail.setText(sb.toString());
        detail.setCaretPosition(0);
    }

    private void removeSelected() {
        int n = 0;
        for (RunItem i : selected()) if (ctx.runner.remove(i)) n++;
        if (n == 0) Ui.info(this, "대기열 상태인 항목만 제거할 수 있습니다.");
    }

    /** 완료된 항목을 같은 기준 시각으로 새 RunItem 을 만들어 다시 실행 (실패 건 재처리용) */
    private void rerunSelected() {
        List<RunItem> again = new ArrayList<>();
        for (RunItem i : selected()) {
            if (i.isFinished()) again.add(new RunItem(i.job, i.baseTime, i.source));
        }
        if (again.isEmpty()) { Ui.info(this, "완료(성공/실패/중지)된 항목을 선택하세요."); return; }
        if (Ui.confirm(this, again.size() + "건을 같은 기준 시각으로 다시 실행할까요?")) ctx.runner.submit(again);
    }

    private void clearFinished() {
        rows.removeIf(RunItem::isFinished);
        model.fireTableDataChanged();
        detail.setText("");
        updateSummary();
    }

    private void openLogs() {
        try {
            Files.createDirectories(ctx.history.getDir());
            Desktop.getDesktop().open(ctx.history.getDir().toFile());
        } catch (Exception e) {
            Ui.info(this, "로그 폴더: " + ctx.history.getDir());
        }
    }

    private void updateSummary() {
        RunItem cur = ctx.runner.getCurrent();
        int ok = 0, fail = 0;
        for (RunItem i : rows) {
            if (i.status == RunItem.Status.SUCCESS) ok++;
            if (i.status == RunItem.Status.FAILED) fail++;
        }
        summary.setText((cur != null ? "진행 중: " + cur.job.getId() + " · " : "") + "대기 " + ctx.runner.queuedCount()
                + " · 성공 " + ok + " · 실패 " + fail + "  ");
    }

    private static final int COL_STATUS = 6;

    /** 실행 현황 표. 상태 = 대기 중 / 진행 중(경과) / 성공 / 실패 / 중지 / 건너뜀, 판정 내용 = 성공·실패 근거 */
    private class Model extends AbstractTableModel {
        private final String[] cols = {"#", "구분", "등록 시각", "작업 ID", "기준 시각", "시작 시각", "상태", "HTTP", "소요(ms)", "판정 내용", "응답 / 메시지"};

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Class<?> getColumnClass(int c) { return c == 0 ? Integer.class : String.class; }

        @Override
        public Object getValueAt(int r, int c) {
            RunItem i = rows.get(r);
            switch (c) {
                case 0: return r + 1;
                case 1: return i.source;
                case 2: return i.queuedAt == null ? "" : i.queuedAt.format(Ui.SECOND);
                case 3: return i.job.getId();
                case 4: return i.baseTime.format(Ui.SECOND);
                case 5: return i.startedAt == null ? "" : i.startedAt.format(Ui.SECOND);
                case COL_STATUS: return i.statusText();
                case 7: return i.result == null || i.result.statusCode < 0 ? "" : String.valueOf(i.result.statusCode);
                case 8: return i.result == null ? "" : String.valueOf(i.result.elapsedMs);
                case 9: return i.result == null ? "" : i.result.judgement;
                case 10: {
                    if (!i.note.isEmpty()) return i.note;
                    if (i.result == null) return "";
                    String b = i.result.responseBody == null ? "" : i.result.responseBody.replaceAll("\\s+", " ").trim();
                    if (b.isEmpty()) return i.result.error;   // 연결 실패 등 응답이 없을 때
                    return b.length() > 200 ? b.substring(0, 200) + "…" : b;
                }
                default: return "";
            }
        }
    }
}

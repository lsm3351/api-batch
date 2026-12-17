package com.batchrunner.ui;

import com.batchrunner.core.MissedRunPlanner;
import com.batchrunner.core.RunItem;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * "누락 배치 복구" 탭: 서버 재기동 등으로 실행되지 못한 회차를 계산해 순서대로 재실행한다.
 *
 * <h3>사용 순서</h3>
 * <ol>
 *   <li>중단 시작 ~ 재기동 완료 시각 입력 (빠른 선택 버튼 제공)</li>
 *   <li>실행 방식 선택 → [누락 회차 계산] → 계획 표에 예정 시각 순으로 표시</li>
 *   <li>필요 없는 회차는 체크 해제 → [선택 항목 순차 실행]</li>
 *   <li>실패한 건은 [실패 건만 다시 선택] → 다시 실행</li>
 * </ol>
 * 계획 표의 항목(RunItem)은 대기열에 들어가는 객체와 같은 객체라서 실행 상태가 이 표에도 바로 반영된다.
 * 각 회차는 원래 예정 시각을 기준 시각으로 실행되므로 {{date-1d:yyyyMMdd}} 같은 날짜 파라미터가 정확하다.
 */
public class RecoveryPanel extends JPanel {

    private final AppContext ctx;
    private final JTextField fromField = new JTextField(14);
    private final JTextField toField = new JTextField(14);
    private final JComboBox<MissedRunPlanner.Mode> modeBox = new JComboBox<>(MissedRunPlanner.Mode.values());
    private final JCheckBox enabledOnly = new JCheckBox("사용 체크된 작업만", true);
    /** 복구 대상 그룹: "전체" 또는 그룹 이름 (그룹 하나만 복구할 때) */
    private final JComboBox<String> groupBox = new JComboBox<>();
    private static final String ALL_GROUPS = "전체";
    private final JLabel summary = new JLabel(" ");
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    /** 현재 계산된 실행 계획 */
    private List<RunItem> items = new ArrayList<>();

    public RecoveryPanel(AppContext ctx) {
        super(new BorderLayout(4, 4));
        this.ctx = ctx;
        setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        LocalDateTime now = LocalDateTime.now().withSecond(0).withNano(0);
        fromField.setText(now.minusHours(1).format(Ui.MINUTE));
        toField.setText(now.format(Ui.MINUTE));

        JPanel cond = new JPanel(new GridLayout(3, 1, 0, 2));
        cond.setBorder(Ui.titled("1. 중단 구간 입력 → 누락 회차 계산"));
        JPanel r1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        r1.add(new JLabel("중단 시작"));
        r1.add(fromField);
        r1.add(new JLabel("~ 재기동 완료"));
        r1.add(toField);
        r1.add(new JLabel(" (yyyy-MM-dd HH:mm)   빠른 선택:"));
        r1.add(Ui.button("최근 1시간", () -> quick(1)));
        r1.add(Ui.button("최근 3시간", () -> quick(3)));
        r1.add(Ui.button("오늘 00시~지금", () -> range(LocalDate.now().atStartOfDay(), LocalDateTime.now())));
        r1.add(Ui.button("어제 00시~지금", () -> range(LocalDate.now().minusDays(1).atStartOfDay(), LocalDateTime.now())));
        r1.add(Ui.button("종료=지금", () -> toField.setText(LocalDateTime.now().format(Ui.MINUTE))));
        cond.add(r1);
        JPanel r2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        r2.add(new JLabel("실행 방식"));
        r2.add(modeBox);
        r2.add(enabledOnly);
        r2.add(new JLabel("   대상 그룹"));
        r2.add(groupBox);
        r2.add(Ui.button("누락 회차 계산", this::calculate));
        cond.add(r2);
        JLabel note = new JLabel("  ※ (시작, 종료] 사이에 크론상 실행됐어야 할 회차를 계산합니다. {{date}} 계열 변수는 '원래 예정 시각' 기준으로 치환됩니다.");
        note.setForeground(Ui.MUTED);
        cond.add(note);
        add(cond, BorderLayout.NORTH);

        Ui.setupTable(table);
        Ui.widths(table, 40, 40, 150, 230, 260, 60, 130, 70, 60, 70, 300);
        table.getColumnModel().getColumn(7).setCellRenderer(Ui.statusRenderer());
        JScrollPane sp = new JScrollPane(table);
        sp.setBorder(Ui.titled("2. 실행 계획 (예정 시각 순으로 순차 실행 · 체크 해제 시 제외)"));
        add(sp, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout());
        JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        btns.add(Ui.button("전체 선택", () -> setAll(true)));
        btns.add(Ui.button("전체 해제", () -> setAll(false)));
        btns.add(Ui.button("실패 건만 다시 선택", this::selectFailed));
        btns.add(Ui.button("▶ 선택 항목 순차 실행", this::run));
        btns.add(Ui.button("■ 전체 중지", () -> ctx.runner.cancelAll()));
        bottom.add(btns, BorderLayout.WEST);
        bottom.add(summary, BorderLayout.EAST);
        add(bottom, BorderLayout.SOUTH);

        ctx.addRunListener(new AppContext.RunListener() {
            @Override public void changed(RunItem item) {
                if (item == null || items.contains(item)) { model.fireTableDataChanged(); updateSummary(); }
            }
        });
        ctx.onJobsChanged(this::reloadGroups);
        reloadGroups();
    }

    /** 그룹 선택 상자를 작업 목록의 그룹으로 다시 채운다 (고른 그룹이 남아 있으면 유지) */
    private void reloadGroups() {
        Object cur = groupBox.getSelectedItem();
        groupBox.removeAllItems();
        groupBox.addItem(ALL_GROUPS);
        for (String g : ctx.config.groupNames()) groupBox.addItem(g);
        groupBox.setSelectedItem(cur != null && ctx.config.groupNames().contains(cur.toString()) ? cur : ALL_GROUPS);
    }

    private void quick(int hours) {
        LocalDateTime now = LocalDateTime.now().withSecond(0).withNano(0);
        range(now.minusHours(hours), now);
    }

    private void range(LocalDateTime from, LocalDateTime to) {
        fromField.setText(from.format(Ui.MINUTE));
        toField.setText(to.withSecond(0).withNano(0).format(Ui.MINUTE));
    }

    /** 입력 구간으로 누락 회차를 계산해 계획 표를 새로 만든다 (이전 계획이 실행 중이면 거부) */
    private void calculate() {
        for (RunItem i : items) {
            if (i.status == RunItem.Status.QUEUED || i.status == RunItem.Status.RUNNING) {
                Ui.error(this, "이전 계획이 아직 실행 중입니다. 완료되거나 중지한 뒤 다시 계산하세요.");
                return;
            }
        }
        LocalDateTime from, to;
        try {
            from = Ui.parseDateTime(fromField.getText());
            to = Ui.parseDateTime(toField.getText());
        } catch (IllegalArgumentException e) {
            Ui.error(this, e.getMessage());
            return;
        }
        if (to.isAfter(LocalDateTime.now().plusMinutes(1))) {
            Ui.error(this, "재기동 완료 시각이 미래입니다. 아직 오지 않은 회차는 실행할 수 없습니다.");
            return;
        }
        Object g = groupBox.getSelectedItem();
        List<com.batchrunner.model.BatchJob> targets = g == null || ALL_GROUPS.equals(g)
                ? ctx.config.getJobs() : ctx.config.jobsInGroup(g.toString());
        MissedRunPlanner.Plan plan = MissedRunPlanner.plan(targets, from, to,
                (MissedRunPlanner.Mode) modeBox.getSelectedItem(), enabledOnly.isSelected(),
                ctx.config.getSettings().maxRunsPerJob, ctx.dowMode());
        items = plan.items;
        model.fireTableDataChanged();
        updateSummary();
        if (!plan.warnings.isEmpty()) {
            Ui.showText(this, "계산 경고", String.join("\n", plan.warnings));
        } else if (items.isEmpty()) {
            Ui.info(this, "해당 구간에 누락된 회차가 없습니다.");
        }
    }

    private void setAll(boolean b) {
        for (RunItem i : items) if (!busy(i)) i.selected = b;
        model.fireTableDataChanged();
        updateSummary();
    }

    private void selectFailed() {
        for (RunItem i : items) {
            if (busy(i)) continue;
            i.selected = i.status == RunItem.Status.FAILED || i.status == RunItem.Status.CANCELLED || i.status == RunItem.Status.SKIPPED;
        }
        model.fireTableDataChanged();
        updateSummary();
    }

    private static boolean busy(RunItem i) {
        return i.status == RunItem.Status.QUEUED || i.status == RunItem.Status.RUNNING;
    }

    /** 체크된 항목을 표 순서(예정 시각 순) 그대로 하나의 묶음으로 대기열에 넣는다 */
    private void run() {
        List<RunItem> sel = new ArrayList<>();
        for (RunItem i : items) if (i.selected && !busy(i)) sel.add(i);
        if (sel.isEmpty()) { Ui.info(this, "실행할 항목이 없습니다. 먼저 '누락 회차 계산'을 하세요."); return; }
        if (!Ui.confirm(this, sel.size() + "건을 예정 시각 순서대로 실행합니다.\n"
                + "첫 항목: " + sel.get(0).job.getId() + " (" + sel.get(0).baseTime.format(Ui.SECOND) + ")\n"
                + "마지막: " + sel.get(sel.size() - 1).job.getId() + " (" + sel.get(sel.size() - 1).baseTime.format(Ui.SECOND) + ")\n\n계속할까요?")) return;
        ctx.runner.submit(sel);
        model.fireTableDataChanged();
        updateSummary();
    }

    private void updateSummary() {
        int sel = 0, ok = 0, fail = 0, wait = 0;
        for (RunItem i : items) {
            if (i.selected) sel++;
            if (i.status == RunItem.Status.SUCCESS) ok++;
            if (i.status == RunItem.Status.FAILED) fail++;
            if (busy(i)) wait++;
        }
        summary.setText("계획 " + items.size() + "건 · 선택 " + sel + " · 진행 " + wait + " · 성공 " + ok + " · 실패 " + fail + "  ");
    }

    private class Model extends AbstractTableModel {
        private final String[] cols = {"실행", "순번", "예정 시각(기준)", "작업 ID", "설명", "Method", "크론", "상태", "HTTP", "소요(ms)", "메시지"};

        @Override public int getRowCount() { return items.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Class<?> getColumnClass(int c) { return c == 0 ? Boolean.class : c == 1 ? Integer.class : String.class; }
        @Override public boolean isCellEditable(int r, int c) { return c == 0 && !busy(items.get(r)); }

        @Override
        public Object getValueAt(int r, int c) {
            RunItem i = items.get(r);
            switch (c) {
                case 0: return i.selected;
                case 1: return r + 1;
                case 2: return i.baseTime.format(Ui.SECOND);
                case 3: return i.job.getId();
                case 4: return i.job.getDescription();
                case 5: return i.job.getMethod();
                case 6: return i.job.getCron();
                case 7: return i.statusText();
                case 8: return i.result == null || i.result.statusCode < 0 ? "" : String.valueOf(i.result.statusCode);
                case 9: return i.result == null ? "" : String.valueOf(i.result.elapsedMs);
                case 10: return !i.note.isEmpty() ? i.note : i.result == null ? "" : i.result.shortMessage();
                default: return "";
            }
        }

        @Override
        public void setValueAt(Object v, int r, int c) {
            items.get(r).selected = Boolean.TRUE.equals(v);
            fireTableRowsUpdated(r, r);
            updateSummary();
        }
    }
}

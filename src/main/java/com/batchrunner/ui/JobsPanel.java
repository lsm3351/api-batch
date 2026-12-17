package com.batchrunner.ui;

import com.batchrunner.core.CronExpression;
import com.batchrunner.core.RunItem;
import com.batchrunner.importer.HttpFileParser;
import com.batchrunner.importer.PostmanImporter;
import com.batchrunner.importer.ScheduleTableImporter;
import com.batchrunner.model.BatchJob;
import com.batchrunner.model.KeyValue;

import javax.swing.BorderFactory;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * "배치 작업" 탭: 작업 목록 관리 + 즉시 순차 실행.
 *
 * <ul>
 *   <li>새 작업 / 수정(더블클릭) → {@link JobEditorDialog} 에서 직접 입력</li>
 *   <li>▲▼ 순서 변경: 목록 순서 = "사용 작업 전체 순차 실행" 의 실행 순서 = 복구 시 같은 시각 작업들의 순서</li>
 *   <li>표의 [사용]/[스케줄] 체크박스는 바로 저장된다</li>
 *   <li>가져오기: Postman 컬렉션(요청 정보), IntelliJ HTTP 요청 파일(.http), 엑셀 표 붙여넣기(작업ID·크론 일괄 등록)</li>
 *   <li>행 오른쪽 [▶ 실행]: 그 작업 한 건을 확인 없이 즉시 대기열에 넣음</li>
 *   <li>실행: 선택한 작업(Ctrl/Shift 다중 선택) 또는 사용 작업 전체를 목록 순서대로 대기열에 넣는다.
 *       기준 시각 = 지금</li>
 *   <li>아래쪽 실행 상세: 고른 작업(실행 중이면 그 작업)의 IN(요청)·OUT(응답) 원문과 실행 로그 ({@link RunDetailPanel})</li>
 *   <li>그룹: 왼쪽 그룹 목록에서 그룹을 고르면 그 그룹 작업만 보이고, 아래 실행 버튼이
 *       "그룹 순차 실행"으로 바뀐다. 그룹 지정은 [그룹 지정…] 버튼 또는 표 오른쪽 클릭 메뉴</li>
 * </ul>
 * 그룹을 고르거나 검색어가 있으면 view(보이는 목록)는 전체 목록(config.jobs)의 부분집합이다.
 * 행 번호 ↔ 작업 변환은 view 로 한다.
 */
public class JobsPanel extends JPanel {

    private final AppContext ctx;
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JTextField filter = new JTextField(18);
    private final JLabel countLabel = new JLabel();
    private List<BatchJob> view = new ArrayList<>();
    private Runnable showQueue = () -> { };

    /** 왼쪽 그룹 목록 */
    private final javax.swing.DefaultListModel<GroupEntry> groupModel = new javax.swing.DefaultListModel<>();
    private final javax.swing.JList<GroupEntry> groupList = new javax.swing.JList<>(groupModel);
    /** 지금 보고 있는 그룹: null = 전체, "" = 그룹 없음, 그 외 = 그룹 이름 */
    private String groupKey = null;
    /** 그룹 목록을 다시 만드는 중에는 선택 이벤트를 무시 */
    private boolean rebuildingGroups;
    /** "사용 작업 전체 순차 실행" ↔ "그룹 순차 실행" (보고 있는 그룹에 따라 바뀜) */
    private final javax.swing.JButton runAllBtn = Ui.button("▶ 사용 작업 전체 순차 실행", this::runAllEnabled);
    /** 하단 실행 상세 (IN / OUT / 실행 로그) */
    private final RunDetailPanel detail;

    public JobsPanel(AppContext ctx) {
        super(new BorderLayout(4, 4));
        this.ctx = ctx;
        this.detail = new RunDetailPanel(ctx);
        setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        JPanel top = new JPanel(new BorderLayout());
        JPanel edit = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        edit.add(Ui.button("새 작업", this::addJob));
        edit.add(Ui.button("수정", this::editSelected));
        edit.add(Ui.button("복제", this::duplicate));
        edit.add(Ui.button("삭제", this::delete));
        edit.add(new JLabel("  순서"));
        edit.add(Ui.button("▲", () -> move(-1)));
        edit.add(Ui.button("▼", () -> move(1)));
        edit.add(new JLabel("   가져오기"));
        edit.add(Ui.button("Postman 컬렉션", this::importPostman));
        edit.add(Ui.button("IntelliJ HTTP", this::importHttpFile));
        edit.add(Ui.button("엑셀 표 붙여넣기", this::importTable));
        top.add(edit, BorderLayout.WEST);
        JPanel search = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        search.add(new JLabel("검색"));
        search.add(filter);
        top.add(search, BorderLayout.EAST);
        add(top, BorderLayout.NORTH);

        Ui.setupTable(table);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        Ui.widths(table, 40, 50, 30, 110, 220, 200, 60, 280, 120, 150, 170, 130, 120, 300, 80);
        table.getColumnModel().getColumn(0).setMinWidth(40);   // 왼쪽 그룹 패널 때문에 좁아져도 "사용"/"스케줄" 글자는 보이게
        table.getColumnModel().getColumn(1).setMinWidth(50);
        table.getColumnModel().getColumn(COL_STATUS).setCellRenderer(Ui.statusRenderer());
        // 맨 오른쪽 "실행" 열: 행마다 즉시 실행 버튼
        javax.swing.table.TableColumn runCol = table.getColumnModel().getColumn(COL_RUN);
        runCol.setMinWidth(80);
        runCol.setMaxWidth(90);
        runCol.setCellRenderer(new RunButtonRenderer());
        table.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int col = table.columnAtPoint(e.getPoint());
                int row = table.rowAtPoint(e.getPoint());
                if (col == COL_RUN) {
                    if (e.getClickCount() == 1 && row >= 0 && row < view.size()) runNow(view.get(row));
                    return;   // 버튼 열은 더블클릭해도 편집창을 열지 않음
                }
                if (e.getClickCount() == 2 && col > 1) editSelected();
            }
            @Override public void mousePressed(MouseEvent e) { if (e.isPopupTrigger()) showPopup(e); }
            @Override public void mouseReleased(MouseEvent e) { if (e.isPopupTrigger()) showPopup(e); }
        });
        // 버튼 위에서는 손가락 커서
        table.addMouseMotionListener(new java.awt.event.MouseMotionAdapter() {
            @Override public void mouseMoved(MouseEvent e) {
                boolean onBtn = table.columnAtPoint(e.getPoint()) == COL_RUN && table.rowAtPoint(e.getPoint()) >= 0;
                table.setCursor(onBtn ? java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR) : java.awt.Cursor.getDefaultCursor());
            }
        });
        JPanel tableArea = new JPanel(new BorderLayout(0, 4));
        tableArea.add(new JScrollPane(table), BorderLayout.CENTER);
        javax.swing.JSplitPane split = new javax.swing.JSplitPane(javax.swing.JSplitPane.HORIZONTAL_SPLIT, buildGroupPanel(), tableArea);
        split.setDividerLocation(190);
        split.setBorder(null);
        // 아래쪽: 고른 작업(또는 실행 중인 작업)의 IN(요청) / OUT(응답) / 실행 로그
        javax.swing.JSplitPane vsplit = new javax.swing.JSplitPane(javax.swing.JSplitPane.VERTICAL_SPLIT, split, detail);
        vsplit.setResizeWeight(0.55);
        detail.setPreferredSize(new java.awt.Dimension(100, 280));   // 처음 열 때 아래 창 높이
        detail.setMinimumSize(new java.awt.Dimension(100, 120));
        tableArea.setMinimumSize(new java.awt.Dimension(100, 160));
        vsplit.setBorder(null);
        add(vsplit, BorderLayout.CENTER);
        table.getSelectionModel().addListSelectionListener(e -> {
            if (e.getValueIsAdjusting()) return;
            List<BatchJob> sel = selectedJobs();
            if (!sel.isEmpty()) detail.showJob(sel.get(0));
        });

        JPanel bottom = new JPanel(new BorderLayout());
        JPanel run = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        run.add(Ui.button("▶ 선택 작업 순차 실행", this::runSelected));
        run.add(runAllBtn);
        JLabel hint = new JLabel("  ※ 표의 위→아래 순서대로 하나씩 실행합니다. 한 건만 바로 실행하려면 오른쪽 [▶ 실행]. 더블클릭으로 수정, ▲▼로 순서 변경.");
        hint.setForeground(Ui.MUTED);
        run.add(hint);
        bottom.add(run, BorderLayout.WEST);
        bottom.add(countLabel, BorderLayout.EAST);
        tableArea.add(bottom, BorderLayout.SOUTH);   // 실행 버튼은 표 바로 아래, 그 아래가 실행 상세

        filter.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { refresh(); }
            public void removeUpdate(DocumentEvent e) { refresh(); }
            public void changedUpdate(DocumentEvent e) { refresh(); }
        });
        ctx.onJobsChanged(this::refresh);
        ctx.addRunListener(new AppContext.RunListener() {
            @Override public void changed(RunItem item) { model.fireTableRowsUpdated(0, Math.max(0, view.size() - 1)); }
        });
        ctx.scheduler.onStateChange(() -> SwingUtilities.invokeLater(() -> model.fireTableDataChanged()));
        // 다음 실행 시각 표시 갱신
        new javax.swing.Timer(15000, e -> { if (!view.isEmpty()) model.fireTableRowsUpdated(0, view.size() - 1); }).start();
        // 진행 중인 작업의 경과 시간("진행 중 (12초)")을 1초마다 갱신
        new javax.swing.Timer(1000, e -> {
            RunItem cur = ctx.runner.getCurrent();
            int r = cur == null ? -1 : view.indexOf(cur.job);
            if (r >= 0) model.fireTableCellUpdated(r, COL_STATUS);
        }).start();
        refresh();
    }

    public void setShowQueue(Runnable r) { this.showQueue = r; }

    /** 그룹·검색어로 view 를 다시 만들고 표를 갱신 (선택 상태는 유지) */
    public void refresh() {
        List<BatchJob> selected = selectedJobs();
        rebuildGroups();
        String f = filter.getText().trim().toLowerCase(Locale.ROOT);
        view = new ArrayList<>();
        for (BatchJob j : ctx.config.getJobs()) {
            if (groupKey != null && !j.getGroup().equalsIgnoreCase(groupKey)) continue;
            if (f.isEmpty() || (j.getId() + " " + j.getGroup() + " " + j.getDescription() + " " + j.getUrl() + " " + j.getMemo()).toLowerCase(Locale.ROOT).contains(f)) {
                view.add(j);
            }
        }
        runAllBtn.setText(groupKey == null ? "▶ 사용 작업 전체 순차 실행" : "▶ [" + groupLabel(groupKey) + "] 그룹 순차 실행");
        model.fireTableDataChanged();
        for (BatchJob j : selected) {
            int r = view.indexOf(j);
            if (r >= 0) table.addRowSelectionInterval(r, r);
        }
        int en = 0, sc = 0;
        for (BatchJob j : ctx.config.getJobs()) { if (j.isEnabled()) en++; if (j.isEnabled() && j.isScheduleEnabled()) sc++; }
        countLabel.setText("전체 " + ctx.config.getJobs().size() + "건 · 그룹 " + ctx.config.groupNames().size() + "개 · 사용 " + en + "건 · 스케줄 " + sc + "건  ");
    }

    // ------------------------------------------------------------------ 그룹

    /** 왼쪽 그룹 목록 항목. key: null = 전체, "" = 그룹 없음 */
    private static final class GroupEntry {
        final String key;
        final String label;
        GroupEntry(String key, String label) { this.key = key; this.label = label; }
        @Override public String toString() { return label; }
    }

    private static String groupLabel(String key) {
        return key == null ? "전체" : key.isEmpty() ? "그룹 없음" : key;
    }

    /** 왼쪽 패널: 그룹 목록(작업 수) + 그룹 지정/이름 변경/그룹 풀기 버튼 */
    private JPanel buildGroupPanel() {
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setBorder(Ui.titled("그룹"));
        groupList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        groupList.addListSelectionListener(e -> {
            if (rebuildingGroups || e.getValueIsAdjusting()) return;
            GroupEntry g = groupList.getSelectedValue();
            groupKey = g == null ? null : g.key;
            table.clearSelection();
            refresh();
        });
        p.add(new JScrollPane(groupList), BorderLayout.CENTER);
        JPanel btns = new JPanel(new java.awt.GridLayout(0, 1, 0, 3));
        btns.add(Ui.button("선택 작업 그룹 지정…", this::assignGroup));
        btns.add(Ui.button("그룹 이름 변경…", this::renameGroup));
        btns.add(Ui.button("그룹 풀기", this::ungroup));
        p.add(btns, BorderLayout.SOUTH);
        p.setMinimumSize(new java.awt.Dimension(150, 100));
        return p;
    }

    /** 그룹 목록을 작업 목록에서 다시 만든다. 보고 있던 그룹이 없어졌으면 "전체"로 돌아간다 */
    private void rebuildGroups() {
        rebuildingGroups = true;
        try {
            List<BatchJob> jobs = ctx.config.getJobs();
            groupModel.clear();
            groupModel.addElement(new GroupEntry(null, "전체  (" + jobs.size() + ")"));
            for (String g : ctx.config.groupNames()) {
                groupModel.addElement(new GroupEntry(g, g + "  (" + ctx.config.jobsInGroup(g).size() + ")"));
            }
            int none = ctx.config.jobsInGroup("").size();
            if (none > 0 && none < jobs.size()) groupModel.addElement(new GroupEntry("", "(그룹 없음)  (" + none + ")"));
            int sel = 0;
            for (int i = 0; i < groupModel.size(); i++) {
                String k = groupModel.get(i).key;
                if (k == null ? groupKey == null : groupKey != null && k.equalsIgnoreCase(groupKey)) { sel = i; break; }
            }
            groupKey = groupModel.get(sel).key;
            groupList.setSelectedIndex(sel);
        } finally {
            rebuildingGroups = false;
        }
    }

    /** 이미 있는 그룹과 대소문자만 다르면 기존 이름으로 맞춘다 (모바일 / 모바일 중복 방지) */
    private String canonicalGroup(String name) {
        String n = name == null ? "" : name.trim();
        for (String g : ctx.config.groupNames()) if (g.equalsIgnoreCase(n)) return g;
        return n;
    }

    /** 그룹 이름 입력 창 (기존 그룹에서 고르거나 새로 입력). 취소하면 null, 비우면 "" = 그룹 없음 */
    private String askGroupName(String title, String initial) {
        javax.swing.JComboBox<String> box = new javax.swing.JComboBox<>(ctx.config.groupNames().toArray(new String[0]));
        box.setEditable(true);
        box.setSelectedItem(initial == null ? "" : initial);
        JPanel p = new JPanel(new BorderLayout(4, 6));
        p.add(new JLabel("<html>그룹을 고르거나 새 이름을 입력하세요.<br>비워 두면 '그룹 없음'이 됩니다.</html>"), BorderLayout.NORTH);
        p.add(box, BorderLayout.CENTER);
        int r = JOptionPane.showConfirmDialog(this, p, title, JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (r != JOptionPane.OK_OPTION) return null;
        Object v = box.getEditor().getItem();
        return canonicalGroup(v == null ? "" : v.toString());
    }

    private void assignGroup() {
        List<BatchJob> sel = selectedJobs();
        if (sel.isEmpty()) { Ui.info(this, "그룹을 지정할 작업을 표에서 선택하세요. (Ctrl/Shift+클릭으로 여러 개 선택)"); return; }
        String name = askGroupName("선택한 작업 " + sel.size() + "개의 그룹 지정", sel.get(0).getGroup());
        if (name != null) moveToGroup(sel, name);
    }

    /**
     * 작업들의 그룹을 바꾼다. 다른 그룹을 보고 있었다면 옮긴 작업이 화면에서 사라지지 않도록
     * 옮겨 간 그룹으로 화면을 전환한다.
     */
    private void moveToGroup(List<BatchJob> jobs, String name) {
        String g = canonicalGroup(name);
        for (BatchJob j : jobs) j.setGroup(g);
        if (groupKey != null && !groupKey.equalsIgnoreCase(g)) groupKey = g;
        ctx.fireJobsChanged();
        for (BatchJob j : jobs) { int r = view.indexOf(j); if (r >= 0) table.addRowSelectionInterval(r, r); }
    }

    private void renameGroup() {
        if (groupKey == null || groupKey.isEmpty()) { Ui.info(this, "왼쪽 목록에서 이름을 바꿀 그룹을 선택하세요."); return; }
        String old = groupKey;
        Object v = JOptionPane.showInputDialog(this, "'" + old + "' 그룹의 새 이름", "그룹 이름 변경", JOptionPane.PLAIN_MESSAGE, null, null, old);
        if (v == null || v.toString().trim().isEmpty() || v.toString().trim().equals(old)) return;
        String name = canonicalGroup(v.toString());
        if (!name.equalsIgnoreCase(old) && ctx.config.groupNames().contains(name)
                && !Ui.confirm(this, "'" + name + "' 그룹이 이미 있습니다. 두 그룹을 합칠까요?")) return;
        for (BatchJob j : ctx.config.jobsInGroup(old)) j.setGroup(name);
        groupKey = name;
        ctx.fireJobsChanged();
    }

    private void ungroup() {
        if (groupKey == null || groupKey.isEmpty()) { Ui.info(this, "왼쪽 목록에서 풀 그룹을 선택하세요."); return; }
        List<BatchJob> jobs = ctx.config.jobsInGroup(groupKey);
        if (!Ui.confirm(this, "'" + groupKey + "' 그룹을 풀까요?\n작업 " + jobs.size() + "개는 삭제되지 않고 '그룹 없음'으로 옮겨집니다.")) return;
        for (BatchJob j : jobs) j.setGroup("");
        groupKey = null;
        ctx.fireJobsChanged();
    }

    /** 표 오른쪽 클릭 메뉴: 수정 / 즉시 실행 / 그룹 지정(기존 그룹·새 그룹·그룹 없음) */
    private void showPopup(MouseEvent e) {
        int row = table.rowAtPoint(e.getPoint());
        if (row < 0) return;
        if (!table.isRowSelected(row)) table.setRowSelectionInterval(row, row);
        List<BatchJob> sel = selectedJobs();
        javax.swing.JPopupMenu m = new javax.swing.JPopupMenu();
        javax.swing.JMenuItem edit = new javax.swing.JMenuItem("수정");
        edit.addActionListener(a -> editSelected());
        m.add(edit);
        if (sel.size() == 1) {
            javax.swing.JMenuItem run = new javax.swing.JMenuItem("▶ 지금 실행");
            run.addActionListener(a -> runNow(sel.get(0)));
            m.add(run);
        }
        m.addSeparator();
        javax.swing.JMenu grp = new javax.swing.JMenu("그룹 지정 (" + sel.size() + "개)");
        for (String g : ctx.config.groupNames()) {
            javax.swing.JMenuItem it = new javax.swing.JMenuItem(g);
            it.addActionListener(a -> moveToGroup(sel, g));
            grp.add(it);
        }
        if (grp.getItemCount() > 0) grp.addSeparator();
        javax.swing.JMenuItem neu = new javax.swing.JMenuItem("새 그룹…");
        neu.addActionListener(a -> {
            String n = askGroupName("새 그룹", "");
            if (n != null) moveToGroup(sel, n);
        });
        grp.add(neu);
        javax.swing.JMenuItem none = new javax.swing.JMenuItem("그룹 없음으로");
        none.addActionListener(a -> moveToGroup(sel, ""));
        grp.add(none);
        m.add(grp);
        m.show(table, e.getX(), e.getY());
    }

    private List<BatchJob> selectedJobs() {
        List<BatchJob> out = new ArrayList<>();
        for (int r : table.getSelectedRows()) if (r < view.size()) out.add(view.get(r));
        return out;
    }

    private void addJob() {
        BatchJob j = new BatchJob();
        j.setUrl("{{baseUrl}}/");
        j.setGroup(groupKey == null ? "" : groupKey);
        JobEditorDialog d = new JobEditorDialog(SwingUtilities.getWindowAncestor(this), ctx, j, true);
        d.setVisible(true);
        if (d.isSaved()) {
            ctx.config.getJobs().add(j);
            ctx.fireJobsChanged();
            select(j);
        }
    }

    private void editSelected() {
        List<BatchJob> sel = selectedJobs();
        if (sel.isEmpty()) { Ui.info(this, "수정할 작업을 선택하세요."); return; }
        JobEditorDialog d = new JobEditorDialog(SwingUtilities.getWindowAncestor(this), ctx, sel.get(0), false);
        d.setVisible(true);
        if (d.isSaved()) ctx.fireJobsChanged();
    }

    private void duplicate() {
        List<BatchJob> sel = selectedJobs();
        if (sel.isEmpty()) return;
        for (BatchJob s : sel) {
            BatchJob c = s.copy();
            String id = s.getId() + "_copy";
            int n = 2;
            while (ctx.config.findJob(id) != null) id = s.getId() + "_copy" + n++;
            c.setId(id);
            c.setScheduleEnabled(false);
            c.setLastResult("");
            c.setLastJudgement("");
            c.setLastRunAt("");
            ctx.config.getJobs().add(ctx.config.getJobs().indexOf(s) + 1, c);
        }
        ctx.fireJobsChanged();
    }

    private void delete() {
        List<BatchJob> sel = selectedJobs();
        if (sel.isEmpty()) return;
        if (!Ui.confirm(this, sel.size() + "개 작업을 삭제할까요?\n" + sel)) return;
        ctx.config.getJobs().removeAll(sel);
        ctx.fireJobsChanged();
    }

    /**
     * 선택한 작업들을 한 칸 위(-1)/아래(+1)로 이동.
     * 그룹·검색으로 일부만 보이고 있으면 보이는 작업끼리만 자리를 바꾼다 (숨은 작업 위치는 그대로).
     */
    private void move(int dir) {
        List<BatchJob> sel = selectedJobs();
        if (sel.isEmpty()) return;
        moveWithin(ctx.config.getJobs(), view, sel, dir);
        table.clearSelection();
        ctx.fireJobsChanged();
        for (BatchJob j : sel) { int r = view.indexOf(j); if (r >= 0) table.addRowSelectionInterval(r, r); }
    }

    /**
     * all(전체 목록) 안에서 visible(보이는 작업, all 순서와 같음) 끼리만 순서를 바꾼다.
     * 선택된 작업은 선택 안 된 "보이는" 이웃과 자리를 바꾸므로, 여러 개를 골라도 상대 순서가 유지된다.
     */
    static void moveWithin(List<BatchJob> all, List<BatchJob> visible, List<BatchJob> sel, int dir) {
        List<BatchJob> arr = new ArrayList<>(visible);
        int[] slots = new int[arr.size()];
        for (int i = 0; i < arr.size(); i++) slots[i] = all.indexOf(arr.get(i));
        if (dir < 0) {
            for (int i = 1; i < arr.size(); i++) {
                if (sel.contains(arr.get(i)) && !sel.contains(arr.get(i - 1))) { BatchJob t = arr.get(i - 1); arr.set(i - 1, arr.get(i)); arr.set(i, t); }
            }
        } else {
            for (int i = arr.size() - 2; i >= 0; i--) {
                if (sel.contains(arr.get(i)) && !sel.contains(arr.get(i + 1))) { BatchJob t = arr.get(i + 1); arr.set(i + 1, arr.get(i)); arr.set(i, t); }
            }
        }
        for (int i = 0; i < arr.size(); i++) all.set(slots[i], arr.get(i));
    }

    private void select(BatchJob j) {
        int r = view.indexOf(j);
        if (r >= 0) {
            table.setRowSelectionInterval(r, r);
            table.scrollRectToVisible(table.getCellRect(r, 0, true));
        }
    }

    private void runSelected() {
        List<BatchJob> sel = selectedJobs();
        if (sel.isEmpty()) { Ui.info(this, "실행할 작업을 선택하세요. (Ctrl/Shift+클릭으로 여러 개 선택)"); return; }
        runJobs(sel);
    }

    /** 그룹을 보고 있으면 그 그룹의 사용 작업, 아니면 사용 작업 전체를 목록 순서대로 실행 (검색어와 무관) */
    private void runAllEnabled() {
        List<BatchJob> src = groupKey == null ? ctx.config.getJobs() : ctx.config.jobsInGroup(groupKey);
        List<BatchJob> list = new ArrayList<>();
        for (BatchJob j : src) if (j.isEnabled()) list.add(j);
        if (list.isEmpty()) {
            Ui.info(this, groupKey == null ? "사용 체크된 작업이 없습니다." : "[" + groupLabel(groupKey) + "] 에 사용 체크된 작업이 없습니다.");
            return;
        }
        runJobs(list);
    }

    /**
     * 행 오른쪽 [▶ 실행] 버튼: 그 작업 한 건을 확인 창 없이 바로 대기열에 넣는다 (기준 시각 = 지금).
     * 다른 작업이 실행 중이면 그 뒤에 이어서 실행된다. 탭을 옮기지 않으므로 이 표의 상태 열에서
     * 대기 중 → 진행 중 → 성공/실패 를 바로 볼 수 있다.
     * 같은 작업이 이미 대기 중이거나 진행 중이면 중복 실행하지 않는다.
     */
    private void runNow(BatchJob j) {
        if (ctx.runner.isQueuedOrRunning(j)) {
            Ui.info(this, j.getId() + " 은(는) 이미 대기 중이거나 진행 중입니다.");
            return;
        }
        List<RunItem> items = new ArrayList<>();
        items.add(new RunItem(j, LocalDateTime.now().withNano(0), RunItem.SOURCE_MANUAL));
        ctx.runner.submit(items);
        int r = view.indexOf(j);
        if (r >= 0) model.fireTableRowsUpdated(r, r);
    }

    /** "실행" 열을 버튼 모양으로 그린다. 대기 중/진행 중인 작업은 비활성 버튼으로 보여준다. */
    private static class RunButtonRenderer extends javax.swing.JButton implements javax.swing.table.TableCellRenderer {
        RunButtonRenderer() {
            setMargin(new java.awt.Insets(0, 2, 0, 2));
            setFocusable(false);
        }

        @Override
        public java.awt.Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean focus, int r, int c) {
            String s = v == null ? "" : v.toString();
            setText(s);
            setEnabled(s.startsWith("▶"));
            return this;
        }
    }

    /** 확인 후 주어진 순서대로 대기열에 넣고 "실행 현황" 탭으로 이동 */
    private void runJobs(List<BatchJob> jobs) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < jobs.size() && i < 25; i++) sb.append(i + 1).append(". ").append(jobs.get(i).getId()).append('\n');
        if (jobs.size() > 25) sb.append("... 외 ").append(jobs.size() - 25).append("건\n");
        String queued = ctx.runner.isBusy() ? "\n(현재 실행 중인 작업이 있어 대기열 뒤에 추가됩니다)" : "";
        if (!Ui.confirm(this, jobs.size() + "개 작업을 아래 순서대로 실행합니다. (기준 시각 = 지금)\n\n" + sb + queued)) return;
        LocalDateTime now = LocalDateTime.now().withNano(0);
        List<RunItem> items = new ArrayList<>();
        for (BatchJob j : jobs) items.add(new RunItem(j, now, RunItem.SOURCE_MANUAL));
        ctx.runner.submit(items);
        showQueue.run();
    }

    // ------------------------------------------------------------------ 가져오기

    /**
     * Postman 컬렉션 가져오기. 같은 ID 가 있으면 덮어쓸지 묻는다.
     * 덮어쓸 때도 크론·스케줄·사용 여부는 유지한다 (Postman 에는 없는 정보이므로).
     */
    private void importPostman() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Postman Collection(v2.1) 또는 Environment JSON 선택");
        fc.setFileFilter(new FileNameExtensionFilter("JSON 파일", "json"));
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            String text = new String(Files.readAllBytes(fc.getSelectedFile().toPath()), StandardCharsets.UTF_8);
            PostmanImporter.Result r = PostmanImporter.importCollection(text);
            mergeImported("Postman 가져오기", r.jobs, r.variables, r.warnings);
        } catch (Exception e) {
            Ui.error(this, "가져오기 실패: " + e.getMessage());
        }
    }

    /**
     * IntelliJ HTTP Client 형식(.http) 가져오기.
     * 요청 파일 내용을 붙여넣거나 [파일 열기]로 .http / .rest 파일을 불러온 뒤 [확인]을 누르면
     * 요청마다 작업 1개가 목록 끝에 추가된다. 형식은 {@link HttpFileParser} 참고.
     */
    private void importHttpFile() {
        JTextArea ta = new JTextArea(22, 100);
        ta.setFont(Ui.mono());
        ta.setTabSize(4);
        JPanel p = new JPanel(new BorderLayout(4, 6));
        JLabel help = new JLabel("<html>IntelliJ 의 <b>.http 요청 파일</b> 내용을 붙여넣거나 파일을 여세요. 요청마다 작업 1개가 추가됩니다.<br>"
                + "작업 ID = <code># @name</code> 값 → 없으면 <code>###</code> 뒤 제목 → 없으면 URL 마지막 경로. "
                + "<code>@변수 = 값</code> 은 환경 변수로 추가됩니다. 응답 처리 스크립트(<code>&gt; {% %}</code>)는 무시합니다.</html>");
        JPanel north = new JPanel(new BorderLayout(4, 0));
        north.add(help, BorderLayout.CENTER);
        // 가져온 작업을 넣을 그룹 (기본: 지금 보고 있는 그룹, 파일을 열면 비어 있을 때 파일 이름)
        javax.swing.JComboBox<String> groupBox = new javax.swing.JComboBox<>(ctx.config.groupNames().toArray(new String[0]));
        groupBox.setEditable(true);
        groupBox.setSelectedItem(groupKey == null ? "" : groupKey);
        north.add(Ui.button("파일 열기…", () -> {
            JFileChooser fc = new JFileChooser();
            fc.setDialogTitle("IntelliJ HTTP 요청 파일 선택");
            fc.setFileFilter(new FileNameExtensionFilter("HTTP 요청 파일 (*.http, *.rest)", "http", "rest"));
            if (fc.showOpenDialog(p) != JFileChooser.APPROVE_OPTION) return;
            try {
                ta.setText(new String(Files.readAllBytes(fc.getSelectedFile().toPath()), StandardCharsets.UTF_8));
                ta.setCaretPosition(0);
                Object cur = groupBox.getEditor().getItem();
                if (cur == null || cur.toString().trim().isEmpty()) {
                    String fn = fc.getSelectedFile().getName();
                    groupBox.setSelectedItem(fn.contains(".") ? fn.substring(0, fn.lastIndexOf('.')) : fn);
                }
            } catch (Exception ex) {
                Ui.error(p, "파일을 읽을 수 없습니다: " + ex.getMessage());
            }
        }), BorderLayout.EAST);
        p.add(north, BorderLayout.NORTH);
        p.add(new JScrollPane(ta), BorderLayout.CENTER);
        JPanel south = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        south.add(new JLabel("넣을 그룹 (비우면 그룹 없음)"));
        groupBox.setPreferredSize(new java.awt.Dimension(220, groupBox.getPreferredSize().height));
        south.add(groupBox);
        p.add(south, BorderLayout.SOUTH);
        ta.setText("### 예시 - 지우고 붙여넣으세요\n# @name MOB0002_DA_WMS_CMPN_IF\nPOST {{baseUrl}}/batch/run?fromDate={{date-1d:yyyyMMdd}}\n"
                + "Content-Type: application/json\n\n{\"jobId\": \"MOB0002\"}\n");
        ta.selectAll();

        int res = JOptionPane.showConfirmDialog(this, p, "IntelliJ HTTP 요청 가져오기", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (res != JOptionPane.OK_OPTION || ta.getText().trim().isEmpty()) return;
        try {
            HttpFileParser.Result r = HttpFileParser.parse(ta.getText());
            Object gv = groupBox.getEditor().getItem();
            String g = canonicalGroup(gv == null ? "" : gv.toString());
            for (BatchJob j : r.jobs) j.setGroup(g);
            mergeImported("IntelliJ HTTP 가져오기", r.jobs, r.variables, r.warnings);
        } catch (IllegalArgumentException e) {
            Ui.error(this, "가져오기 실패: " + e.getMessage());
        }
    }

    /**
     * 가져온 작업·변수를 현재 목록에 합친다 (Postman / IntelliJ HTTP 공통).
     * <ul>
     *   <li>새 ID → 목록 끝에 추가</li>
     *   <li>같은 ID → 덮어쓸지 묻는다. 덮어쓰면 요청 정보(Method·URL·파라미터·헤더·본문)만 바꾸고
     *       크론·스케줄·사용 여부·최근 결과는 유지 (가져오는 파일에는 없는 정보이므로)</li>
     *   <li>변수 → 같은 이름이 없을 때만 추가 (이미 설정한 값은 건드리지 않음)</li>
     * </ul>
     */
    private void mergeImported(String title, List<BatchJob> jobs, List<KeyValue> variables, List<String> warnings) {
        int added = 0, updated = 0, vars = 0;
        boolean overwrite = false;
        int existing = 0;
        for (BatchJob j : jobs) if (ctx.config.findJob(j.getId()) != null) existing++;
        if (existing > 0) {
            int c = JOptionPane.showConfirmDialog(this, "같은 ID의 작업이 " + existing + "건 있습니다.\n"
                    + "예: 요청 정보(URL·헤더·파라미터·본문)를 덮어씀 (크론·스케줄 설정은 유지)\n아니오: 기존 작업은 건너뜀",
                    title, JOptionPane.YES_NO_CANCEL_OPTION);
            if (c == JOptionPane.CANCEL_OPTION || c == JOptionPane.CLOSED_OPTION) return;
            overwrite = c == JOptionPane.YES_OPTION;
        }
        List<String> addedIds = new ArrayList<>();
        for (BatchJob j : jobs) {
            BatchJob e = ctx.config.findJob(j.getId());
            if (e == null) { ctx.config.getJobs().add(j); added++; addedIds.add(j.getId()); }
            else if (overwrite) {
                e.setMethod(j.getMethod()); e.setUrl(j.getUrl()); e.setParams(j.getParams());
                e.setHeaders(j.getHeaders()); e.setBody(j.getBody());
                e.setBodyMode(j.getBodyMode()); e.setBodyFields(j.getBodyFields());   // 가져온 본문은 JSON 직접 입력 방식
                if (j.getTimeoutSec() > 0) e.setTimeoutSec(j.getTimeoutSec());
                if (e.getDescription().isEmpty()) e.setDescription(j.getDescription());
                if (e.getGroup().isEmpty()) e.setGroup(j.getGroup());   // 이미 지정한 그룹은 유지
                updated++;
            }
        }
        List<String> skippedVars = new ArrayList<>();
        for (KeyValue kv : variables) {
            if (kv.getKey().isEmpty()) continue;
            boolean found = false;
            for (KeyValue v : ctx.config.getVariables()) {
                if (v.getKey().equals(kv.getKey())) {
                    found = true;
                    if (!v.getValue().equals(kv.getValue())) skippedVars.add(kv.getKey() + " (현재값 유지: " + v.getValue() + ")");
                    break;
                }
            }
            if (!found) { ctx.config.getVariables().add(kv); vars++; }
        }
        ctx.fireJobsChanged();
        StringBuilder msg = new StringBuilder("가져오기 완료\n작업 추가 " + added + "건, 갱신 " + updated + "건, 변수 추가 " + vars + "건");
        if (!addedIds.isEmpty()) msg.append("\n\n추가된 작업:\n  ").append(String.join("\n  ", addedIds));
        if (!skippedVars.isEmpty()) msg.append("\n\n이미 있는 변수라 값을 바꾸지 않음:\n  ").append(String.join("\n  ", skippedVars));
        if (!jobs.isEmpty()) msg.append("\n\n※ 가져온 파일에는 스케줄 정보가 없으므로 각 작업의 크론을 입력하거나 '엑셀 표 붙여넣기'로 채우세요.");
        if (!warnings.isEmpty()) msg.append("\n\n경고:\n").append(String.join("\n", warnings));
        Ui.showText(this, title, msg.toString());
    }

    /**
     * 엑셀/배치관리 화면의 표를 붙여넣어 작업을 일괄 등록하거나 크론을 채운다.
     * 기존 작업: 크론 갱신(+ 비어 있는 설명/파라미터만 채움). 없는 작업: URL 템플릿으로 새로 생성.
     */
    private void importTable() {
        JTextArea ta = new JTextArea(16, 90);
        ta.setFont(Ui.mono());
        JTextField urlTpl = new JTextField("{{baseUrl}}/batch/${jobId}", 40);
        javax.swing.JComboBox<String> method = new javax.swing.JComboBox<>(BatchJob.METHODS);
        JPanel p = new JPanel(new BorderLayout(4, 6));
        JLabel help = new JLabel("<html>엑셀/배치관리 화면에서 표를 복사해 붙여넣으세요. <b>1열 = 작업ID</b>, 크론 형식 셀 = 스케줄, "
                + "key=value 셀 = 파라미터, 그 외 첫 텍스트 = 설명으로 인식합니다.<br>"
                + "기존 작업은 크론(과 비어있는 설명)만 갱신, 없는 작업은 아래 URL 템플릿으로 새로 만듭니다.</html>");
        p.add(help, BorderLayout.NORTH);
        p.add(new JScrollPane(ta), BorderLayout.CENTER);
        JPanel tpl = new JPanel(new FlowLayout(FlowLayout.LEFT));
        tpl.add(new JLabel("새 작업 Method"));
        tpl.add(method);
        tpl.add(new JLabel("URL 템플릿 (${jobId} = 작업ID)"));
        tpl.add(urlTpl);
        p.add(tpl, BorderLayout.SOUTH);
        int res = JOptionPane.showConfirmDialog(this, p, "엑셀 표 붙여넣기 (스케줄 일괄 등록)", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (res != JOptionPane.OK_OPTION || ta.getText().trim().isEmpty()) return;

        List<ScheduleTableImporter.Row> rows = ScheduleTableImporter.parse(ta.getText(), ctx.dowMode());
        int added = 0, updated = 0;
        List<String> skipped = new ArrayList<>();
        for (ScheduleTableImporter.Row r : rows) {
            BatchJob e = ctx.config.findJob(r.id);
            if (r.cron.isEmpty()) {
                skipped.add(r.id + " (" + r.note + ")");
                if (e != null) continue;
            }
            if (e != null) {
                if (!r.cron.isEmpty()) e.setCron(r.cron);
                if (e.getDescription().isEmpty()) e.setDescription(r.description);
                if (e.getParams().isEmpty() && !r.params.isEmpty()) e.setParams(r.params);
                updated++;
            } else {
                BatchJob j = new BatchJob();
                j.setId(r.id);
                j.setDescription(r.description);
                j.setCron(r.cron);
                j.setMethod((String) method.getSelectedItem());
                j.setUrl(urlTpl.getText().replace("${jobId}", r.id));
                j.setParams(r.params);
                j.setMemo("엑셀 표 붙여넣기");
                j.setGroup(groupKey == null ? "" : groupKey);
                ctx.config.getJobs().add(j);
                added++;
            }
        }
        ctx.fireJobsChanged();
        StringBuilder msg = new StringBuilder("인식 " + rows.size() + "행 → 추가 " + added + "건, 갱신 " + updated + "건");
        if (!skipped.isEmpty()) msg.append("\n\n크론을 찾지 못한 행:\n").append(String.join("\n", skipped));
        Ui.showText(this, "엑셀 표 붙여넣기 결과", msg.toString());
    }

    // ------------------------------------------------------------------ 표 모델

    /** "상태" 열 번호 (색상 렌더러, 1초 갱신 대상) */
    private static final int COL_STATUS = 12;
    /** "판정 내용" 열 번호 */
    private static final int COL_JUDGEMENT = 13;
    /** 맨 오른쪽 개별 즉시 실행 버튼 열 */
    private static final int COL_RUN = 14;

    /**
     * 작업 목록 표 모델. [사용]/[스케줄] 열만 편집 가능, 나머지는 표시 전용.
     *
     * <p>상태 열: 개별 실행이든 순차 실행이든 대기열 상태를 실시간으로 보여준다.
     * <pre>
     *   대기 중  → 대기열에 들어가 차례를 기다림
     *   진행 중  → 지금 호출 중 (경과 시간 표시)
     *   성공/실패/중지 → 마지막 실행 결과 (설정 파일에 저장되어 재시작 후에도 보임)
     * </pre>
     * 판정 내용 열: 왜 성공/실패로 봤는지. 예) "HTTP 200 · 실패 판정: result=FAILED"
     */
    private class Model extends AbstractTableModel {
        private final String[] cols = {"사용", "스케줄", "#", "그룹", "작업 ID", "설명", "Method", "URL", "크론", "실행 일정",
                "다음 자동 실행", "최근 실행", "상태", "판정 내용", "실행"};

        @Override public int getRowCount() { return view.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Class<?> getColumnClass(int c) { return c <= 1 ? Boolean.class : c == 2 ? Integer.class : String.class; }
        @Override public boolean isCellEditable(int r, int c) { return c <= 1; }

        @Override
        public Object getValueAt(int r, int c) {
            BatchJob j = view.get(r);
            switch (c) {
                case 0: return j.isEnabled();
                case 1: return j.isScheduleEnabled();
                case 2: return ctx.config.getJobs().indexOf(j) + 1;
                case 3: return j.getGroup();
                case 4: return j.getId();
                case 5: return j.getDescription();
                case 6: return j.getMethod();
                case 7: return j.getUrl();
                case 8: return j.getCron();
                case 9: return interval(j);
                case 10: return nextAuto(j);
                case 11: return j.getLastRunAt();
                case COL_STATUS: {
                    RunItem cur = ctx.runner.getCurrent();
                    if (cur != null && cur.job == j) return cur.statusText();
                    if (ctx.runner.isQueuedOrRunning(j)) return "대기 중";
                    return j.getLastResult();
                }
                case COL_JUDGEMENT: {
                    if (ctx.runner.isQueuedOrRunning(j)) return "";
                    return j.getLastJudgement();
                }
                case COL_RUN: {
                    RunItem cur = ctx.runner.getCurrent();
                    if (cur != null && cur.job == j) return "진행 중";
                    if (ctx.runner.isQueuedOrRunning(j)) return "대기 중";
                    return "▶ 실행";
                }
                default: return "";
            }
        }

        /** "실행 일정" 열: 크론을 "매월 말일 23:30" 같은 문장으로 (못 바꾸면 주기 설명) + 예약 건수 */
        private String interval(BatchJob j) {
            String res = "";
            int future = 0, past = 0;
            LocalDateTime now = LocalDateTime.now();
            for (String r : j.getReservations()) {
                LocalDateTime t = BatchJob.parseReservation(r);
                if (t != null && t.isAfter(now)) future++; else past++;
            }
            if (future > 0) res = "한 번 실행 " + future + "건";
            if (past > 0) res += (res.isEmpty() ? "" : ", ") + "지난 예약 " + past + "건";
            if (j.getCron().isEmpty()) return res;
            String d;
            try {
                d = com.batchrunner.core.ScheduleText.describe(j.getCron(), ctx.dowMode());
                if (d == null) d = CronExpression.parse(j.getCron(), ctx.dowMode()).describeInterval();
            } catch (IllegalArgumentException e) {
                d = "크론 오류";
            }
            return res.isEmpty() ? d : d + " · " + res;
        }

        /**
         * "다음 자동 실행" 열: 크론 스케줄(스케줄러 실행 중일 때)과 한 번 실행 예약 중 빠른 것.
         * 예약이면 "(한 번)" 표시, 스케줄러가 꺼져 있으면 "(스케줄러 정지)".
         */
        private String nextAuto(BatchJob j) {
            if (!j.isEnabled()) return "";
            LocalDateTime cron = j.isScheduleEnabled() ? ctx.scheduler.getNextFire(j) : null;
            LocalDateTime res = j.nextReservation(LocalDateTime.now());
            boolean wantsCron = j.isScheduleEnabled() && !j.getCron().isEmpty();
            if (cron == null && res == null) return wantsCron && !ctx.scheduler.isRunning() ? "(스케줄러 정지)" : "";
            String stop = ctx.scheduler.isRunning() ? "" : " · 스케줄러 정지";
            if (res != null && (cron == null || res.isBefore(cron))) return res.format(Ui.SECOND) + " (한 번)" + stop;
            return cron.format(Ui.SECOND);
        }

        @Override
        public void setValueAt(Object v, int r, int c) {
            BatchJob j = view.get(r);
            boolean b = Boolean.TRUE.equals(v);
            if (c == 0) j.setEnabled(b);
            if (c == 1) {
                if (b && (j.getCron().isEmpty() || CronExpression.validate(j.getCron(), ctx.dowMode()) != null)) {
                    Ui.error(JobsPanel.this, "올바른 크론이 있어야 스케줄을 켤 수 있습니다.");
                    return;
                }
                j.setScheduleEnabled(b);
            }
            ctx.fireJobsChanged();
        }
    }
}

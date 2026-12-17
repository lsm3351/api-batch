package com.batchrunner.ui;

import com.batchrunner.core.BodyGrid;
import com.batchrunner.core.CronExpression;
import com.batchrunner.core.ExecutionResult;
import com.batchrunner.core.HttpExecutor;
import com.batchrunner.core.ScheduleText;
import com.batchrunner.importer.CurlParser;
import com.batchrunner.model.BatchJob;
import com.batchrunner.util.Json;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 배치 작업 직접 입력/수정 화면 (Postman 요청 편집 화면과 비슷한 구성).
 *
 * <pre>
 *   작업 ID / 그룹 / 설명
 *   [Method ▼] [URL                                 ] [cURL 붙여넣기]
 *   스케줄  [매월 말일 23:30       ] [스케줄 도우미…]   ← 날짜·시간 문장 또는 크론. 문장은 저장 시 크론으로 자동 변환
 *           ✔ 크론 0 30 23 L * ? · 다음: ...           ← 입력하는 즉시 검증 + 다음 실행 시각 미리보기
 *   한 번 실행 [2026-12-20 21:00, 내일 07:30] [추가…]   ← 특정 일시에 한 번만 자동 실행 (스케줄러가 켜져 있어야 함)
 *   [파라미터] [헤더] [본문] 탭
 *   [요청 미리보기] [테스트 호출] [변수 도움말]                [저장] [취소]
 * </pre>
 *
 * <p>원본(original)이 아닌 복사본(work)을 편집하고, 저장 시 검증을 통과하면 원본에 값만 복사한다.
 * 취소하면 원본은 그대로다. (대기열·스케줄러가 원본 객체를 참조하므로 객체 교체 금지)
 */
public class JobEditorDialog extends JDialog {

    private final AppContext ctx;
    private final BatchJob original;
    private final BatchJob work;
    private boolean saved;

    private final JTextField idField = new JTextField();
    private final JTextField descField = new JTextField();
    /** 그룹: 기존 그룹에서 고르거나 새 이름 입력 (비우면 그룹 없음) */
    private final JComboBox<String> groupBox = new JComboBox<>();
    private final JCheckBox enabledBox = new JCheckBox("사용 (복구·일괄 실행 대상)");
    private final JCheckBox scheduleBox = new JCheckBox("스케줄 자동 실행 (이 프로그램의 스케줄러가 크론대로 호출)");
    private final JComboBox<String> methodBox = new JComboBox<>(BatchJob.METHODS);
    private final JTextField urlField = new JTextField();
    private final JTextField cronField = new JTextField();
    private final JLabel cronInfo = new JLabel(" ");
    /** 한 번 실행 예약: 쉼표로 여러 개 */
    private final JTextField resField = new JTextField();
    private final JLabel resInfo = new JLabel(" ");
    /** 편집창을 열 때 이미 지나 있던 예약 (실행되지 않음). 저장하면 지워진다 */
    private final List<String> pastReservations = new java.util.ArrayList<>();
    private final JSpinner timeoutSpin = new JSpinner(new SpinnerNumberModel(0, 0, 86400, 10));
    private final JTextField successField = new JTextField();
    private final JTextField memoField = new JTextField();
    private final JTextArea bodyArea = new JTextArea();
    private final KeyValuePanel paramsPanel;
    private final KeyValuePanel headersPanel;
    /** 본문 그리드 (키 경로 · 타입 · 값) */
    private final BodyGridPanel gridPanel;
    private final javax.swing.JRadioButton jsonRadio = new javax.swing.JRadioButton("JSON 직접 입력");
    private final javax.swing.JRadioButton gridRadio = new javax.swing.JRadioButton("그리드 (키-값 목록)");
    private final JPanel bodyCards = new JPanel(new java.awt.CardLayout());

    public JobEditorDialog(Window owner, AppContext ctx, BatchJob job, boolean isNew) {
        super(owner, isNew ? "배치 작업 등록" : "배치 작업 수정 - " + job.getId(), ModalityType.APPLICATION_MODAL);
        this.ctx = ctx;
        this.original = job;
        this.work = job.copy();
        this.paramsPanel = new KeyValuePanel(work.getParams(), "파라미터", "값");
        this.headersPanel = new KeyValuePanel(work.getHeaders(), "헤더", "값");
        this.gridPanel = new BodyGridPanel(work.getBodyFields());
        build();
        load();
        setSize(980, 760);
        setLocationRelativeTo(owner);
    }

    public boolean isSaved() { return saved; }

    private void build() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(10, 10, 4, 10));
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(3, 3, 3, 3);
        g.fill = GridBagConstraints.HORIZONTAL;
        int y = 0;

        addRow(form, g, y++, "작업 ID *", idField);
        for (String gname : ctx.config.groupNames()) groupBox.addItem(gname);
        groupBox.setEditable(true);
        groupBox.setToolTipText("목록 화면에서 그룹별로 묶어 보고, 그룹 단위로 순차 실행할 수 있습니다. 비우면 그룹 없음");
        JPanel groupRow = new JPanel(new BorderLayout(6, 0));
        groupRow.add(groupBox, BorderLayout.CENTER);
        JLabel groupHint = new JLabel("기존 그룹에서 고르거나 새 이름 입력 (비우면 그룹 없음)");
        groupHint.setForeground(Ui.MUTED);
        groupRow.add(groupHint, BorderLayout.EAST);
        addRow(form, g, y++, "그룹", groupRow);
        addRow(form, g, y++, "설명", descField);

        JPanel urlRow = new JPanel(new BorderLayout(4, 0));
        methodBox.setPreferredSize(new Dimension(100, methodBox.getPreferredSize().height));
        urlRow.add(methodBox, BorderLayout.WEST);
        urlRow.add(urlField, BorderLayout.CENTER);
        urlRow.add(Ui.button("cURL / HTTP 붙여넣기", this::pasteCurl), BorderLayout.EAST);
        urlField.setToolTipText("예: {{baseUrl}}/batch/run   (쿼리스트링은 아래 '파라미터' 탭에 입력)");
        addRow(form, g, y++, "요청 URL *", urlRow);

        JPanel cronRow = new JPanel(new BorderLayout(6, 0));
        cronRow.add(cronField, BorderLayout.CENTER);
        cronRow.add(Ui.button("스케줄 도우미…", this::openHelper), BorderLayout.EAST);
        cronInfo.setForeground(Ui.MUTED);
        cronRow.add(cronInfo, BorderLayout.SOUTH);
        cronField.setToolTipText("<html>날짜·시간으로 입력: 매일 21:00 / 평일 09:00 / 매주 월,수 08:00 / 매월 1일 02:00 / 매월 말일 23:30 / 10분마다 / 매시 30분"
                + "<br>또는 크론(초 분 시 일 월 요일): 0 0/5 * * * ?</html>");
        cronField.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { updateCronInfo(); }
            public void removeUpdate(DocumentEvent e) { updateCronInfo(); }
            public void changedUpdate(DocumentEvent e) { updateCronInfo(); }
        });
        addRow(form, g, y++, "스케줄", cronRow);

        JPanel resRow = new JPanel(new BorderLayout(6, 0));
        resRow.add(resField, BorderLayout.CENTER);
        resRow.add(Ui.button("일시 추가…", this::addReservation), BorderLayout.EAST);
        resInfo.setForeground(Ui.MUTED);
        resRow.add(resInfo, BorderLayout.SOUTH);
        resField.setToolTipText("특정 일시에 한 번만 자동 실행. 여러 개는 쉼표로 구분. 예) 2026-12-20 21:00, 내일 07:30, 12-31 23:00");
        resField.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { updateResInfo(); }
            public void removeUpdate(DocumentEvent e) { updateResInfo(); }
            public void changedUpdate(DocumentEvent e) { updateResInfo(); }
        });
        addRow(form, g, y++, "한 번 실행", resRow);

        JPanel flags = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        flags.add(enabledBox);
        flags.add(new JLabel("    "));
        flags.add(scheduleBox);
        addRow(form, g, y++, "", flags);

        JPanel opt = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        opt.add(new JLabel("타임아웃(초, 0=기본값)"));
        timeoutSpin.setPreferredSize(new Dimension(80, timeoutSpin.getPreferredSize().height));
        opt.add(timeoutSpin);
        opt.add(new JLabel("   성공 판단 문자열(선택)"));
        successField.setColumns(18);
        successField.setToolTipText("비워두면 HTTP 2xx 면 성공. 입력하면 응답 본문에 이 문자열이 있어야 성공 (예: \"result\":\"SUCCESS\")");
        opt.add(successField);
        addRow(form, g, y++, "옵션", opt);
        addRow(form, g, y++, "메모", memoField);

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("파라미터 (Query String)", paramsPanel);
        tabs.addTab("헤더 (Headers)", headersPanel);
        // 본문: [JSON 직접 입력] / [그리드] 두 방식. 전환하면 현재 내용을 다른 방식으로 변환해 옮긴다
        JPanel jsonPanel = new JPanel(new BorderLayout(4, 4));
        bodyArea.setFont(Ui.mono());
        bodyArea.setTabSize(2);
        jsonPanel.add(new JScrollPane(bodyArea), BorderLayout.CENTER);
        JPanel bodyBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        bodyBtns.add(Ui.button("JSON 정렬", this::formatJson));
        bodyBtns.add(Ui.button("JSON 검사", this::checkJson));
        JLabel bodyHint = new JLabel("POST/PUT 의 JSON Body. Content-Type 헤더가 없으면 자동으로 application/json 지정. {{변수}} 사용 가능");
        bodyHint.setForeground(Ui.MUTED);
        bodyBtns.add(bodyHint);
        jsonPanel.add(bodyBtns, BorderLayout.SOUTH);

        bodyCards.add(jsonPanel, BatchJob.BODY_JSON);
        bodyCards.add(gridPanel, BatchJob.BODY_GRID);
        javax.swing.ButtonGroup bg = new javax.swing.ButtonGroup();
        bg.add(jsonRadio);
        bg.add(gridRadio);
        jsonRadio.addActionListener(e -> switchBodyMode(false));
        gridRadio.addActionListener(e -> switchBodyMode(true));
        JPanel modeRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        modeRow.add(new JLabel("입력 방식:"));
        modeRow.add(jsonRadio);
        modeRow.add(gridRadio);
        JLabel modeHint = new JLabel("  그리드는 실행할 때 자동으로 JSON 본문으로 바뀌어 전송됩니다");
        modeHint.setForeground(Ui.MUTED);
        modeRow.add(modeHint);
        JPanel bodyPanel = new JPanel(new BorderLayout(4, 4));
        bodyPanel.add(modeRow, BorderLayout.NORTH);
        bodyPanel.add(bodyCards, BorderLayout.CENTER);
        tabs.addTab("본문 (Body)", bodyPanel);
        tabs.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));

        JPanel bottom = new JPanel(new BorderLayout());
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT));
        left.add(Ui.button("요청 미리보기", this::preview));
        left.add(Ui.button("테스트 호출", this::testRun));
        left.add(Ui.button("변수 도움말", () -> Ui.showText(this, "변수 도움말", com.batchrunner.core.VariableResolver.help())));
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        right.add(Ui.button("저장", this::save));
        right.add(Ui.button("취소", this::dispose));
        bottom.add(left, BorderLayout.WEST);
        bottom.add(right, BorderLayout.EAST);

        JPanel root = new JPanel(new BorderLayout());
        root.add(form, BorderLayout.NORTH);
        root.add(tabs, BorderLayout.CENTER);
        root.add(bottom, BorderLayout.SOUTH);
        setContentPane(root);
        getRootPane().registerKeyboardAction(e -> dispose(),
                javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), JPanel.WHEN_IN_FOCUSED_WINDOW);
    }

    private static void addRow(JPanel p, GridBagConstraints g, int y, String label, java.awt.Component c) {
        g.gridx = 0; g.gridy = y; g.weightx = 0;
        p.add(new JLabel(label), g);
        g.gridx = 1; g.weightx = 1;
        p.add(c, g);
    }

    private void load() {
        idField.setText(work.getId());
        descField.setText(work.getDescription());
        groupBox.setSelectedItem(work.getGroup());
        enabledBox.setSelected(work.isEnabled());
        scheduleBox.setSelected(work.isScheduleEnabled());
        methodBox.setSelectedItem(work.getMethod());
        urlField.setText(work.getUrl());
        cronField.setText(displaySchedule(work.getCron()));
        LocalDateTime now = LocalDateTime.now();
        List<String> future = new java.util.ArrayList<>();
        pastReservations.clear();
        for (String r : work.getReservations()) {
            LocalDateTime t = BatchJob.parseReservation(r);
            if (t != null && t.isAfter(now)) future.add(r); else pastReservations.add(r);
        }
        resField.setText(String.join(", ", future));
        updateResInfo();
        timeoutSpin.setValue(work.getTimeoutSec());
        successField.setText(work.getSuccessContains());
        memoField.setText(work.getMemo());
        bodyArea.setText(work.getBody());
        bodyArea.setCaretPosition(0);
        gridPanel.setRows(work.getBodyFields());
        (work.isGridBody() ? gridRadio : jsonRadio).setSelected(true);
        showBodyCard();
        paramsPanel.refresh();
        headersPanel.refresh();
        updateCronInfo();
    }

    /** 입력값 → work */
    private void collect() {
        paramsPanel.stopEditing();
        headersPanel.stopEditing();
        work.setId(idField.getText());
        work.setDescription(descField.getText());
        Object gv = groupBox.getEditor().getItem();
        String gname = gv == null ? "" : gv.toString().trim();
        for (String e : ctx.config.groupNames()) if (e.equalsIgnoreCase(gname)) gname = e;   // 대소문자만 다르면 기존 이름으로
        work.setGroup(gname);
        work.setEnabled(enabledBox.isSelected());
        work.setScheduleEnabled(scheduleBox.isSelected());
        work.setMethod((String) methodBox.getSelectedItem());
        work.setUrl(urlField.getText());
        // "매일 21:00" 같은 문장은 크론으로 변환해 저장. 변환할 수 없으면 원문 그대로 두고 save() 에서 오류 표시
        try {
            work.setCron(cronField.getText().trim().isEmpty() ? "" : ScheduleText.toCron(cronField.getText()));
        } catch (IllegalArgumentException e) {
            work.setCron(cronField.getText());
        }
        try {
            work.setReservations(parseReservations());
        } catch (IllegalArgumentException ignored) {
            // save() 에서 다시 검사해 오류 표시
        }
        work.setTimeoutSec((Integer) timeoutSpin.getValue());
        work.setSuccessContains(successField.getText());
        work.setMemo(memoField.getText());
        gridPanel.stopEditing();
        work.setBodyFields(gridPanel.getRows());
        if (gridRadio.isSelected()) {
            // 그리드 방식: 실행은 bodyFields 로 하고, body 에는 같은 내용의 JSON 텍스트를 보관 (내보내기·복사용)
            work.setBodyMode(BatchJob.BODY_GRID);
            work.setBody(BodyGrid.toJsonText(gridPanel.getRows(), new java.util.ArrayList<>()));
        } else {
            work.setBodyMode(BatchJob.BODY_JSON);
            work.setBody(bodyArea.getText());
        }
    }

    /** 지금 보이는 본문 입력 방식 (라디오 버튼은 전환 실패 시 되돌리므로 따로 기억) */
    private boolean gridShown;

    private void showBodyCard() {
        gridShown = gridRadio.isSelected();
        ((java.awt.CardLayout) bodyCards.getLayout()).show(bodyCards, gridRadio.isSelected() ? BatchJob.BODY_GRID : BatchJob.BODY_JSON);
    }

    /**
     * 본문 입력 방식 전환. JSON → 그리드는 JSON 을 펼쳐 줄로, 그리드 → JSON 은 조립한 JSON 텍스트로 옮긴다.
     * 변환할 수 없으면(문법 오류 등) 알리고 원래 방식으로 되돌린다.
     */
    private void switchBodyMode(boolean toGrid) {
        if (toGrid == gridShown) return;
        if (toGrid) {
            String text = bodyArea.getText();
            try {
                gridPanel.setRows(BodyGrid.fromJson(text));
            } catch (IllegalArgumentException e) {
                if (!Ui.confirm(this, "현재 JSON 을 그리드로 바꿀 수 없습니다.\n" + e.getMessage()
                        + "\n\n그리드를 빈 상태로 시작할까요?\n(그리드 방식으로 저장하면 지금의 JSON 내용은 그리드 내용으로 바뀝니다)")) {
                    jsonRadio.setSelected(true);
                    return;
                }
                gridPanel.setRows(new java.util.ArrayList<>());
            }
        } else {
            gridPanel.stopEditing();
            List<String> errors = new java.util.ArrayList<>();
            String text = BodyGrid.toJsonText(gridPanel.getRows(), errors);
            if (!errors.isEmpty()) {
                Ui.error(this, "그리드 값에 오류가 있어 JSON 으로 바꿀 수 없습니다.\n" + String.join("\n", errors));
                gridRadio.setSelected(true);
                return;
            }
            bodyArea.setText(text);
            bodyArea.setCaretPosition(0);
        }
        showBodyCard();
    }

    /**
     * 저장된 크론을 편집창에 보여줄 글: 문장으로 바꿔도 같은 크론이 되면 문장("매월 말일 23:30"),
     * 아니면 크론 원문 (서버 크론을 그대로 붙여넣은 경우 등 원문 형식을 보존)
     */
    private String displaySchedule(String cron) {
        if (cron == null || cron.isEmpty()) return "";
        String d = ScheduleText.describe(cron, ctx.dowMode());
        try {
            if (d != null && ScheduleText.toCron(d).equals(cron.trim())) return d;
        } catch (IllegalArgumentException ignored) {
            // 원문 표시
        }
        return cron;
    }

    /** 스케줄 도우미를 열어 반복 스케줄은 스케줄 칸에, 한 번 실행은 예약 칸에 넣는다 */
    private void openHelper() {
        ScheduleHelperDialog d = new ScheduleHelperDialog(this, ctx);
        d.setVisible(true);
        if (d.getScheduleText() != null) cronField.setText(d.getScheduleText());
        if (d.getReservation() != null) appendReservation(d.getReservation());
    }

    private void addReservation() {
        String def = LocalDateTime.now().plusDays(1).withHour(21).withMinute(0).format(ScheduleText.DATE_TIME);
        Object v = JOptionPane.showInputDialog(this, "<html>한 번 실행할 일시<br>예) 2026-12-20 21:00 / 내일 07:30 / 12-31 23:00 / 모레 오후 9시</html>",
                "한 번 실행 일시 추가", JOptionPane.PLAIN_MESSAGE, null, null, def);
        if (v == null || v.toString().trim().isEmpty()) return;
        try {
            LocalDateTime t = ScheduleText.parseDateTime(v.toString(), LocalDateTime.now());
            if (!t.isAfter(LocalDateTime.now())) { Ui.error(this, "이미 지난 일시입니다: " + t.format(ScheduleText.DATE_TIME)); return; }
            appendReservation(t.format(ScheduleText.DATE_TIME));
        } catch (IllegalArgumentException e) {
            Ui.error(this, e.getMessage());
        }
    }

    private void appendReservation(String r) {
        String cur = resField.getText().trim();
        resField.setText(cur.isEmpty() ? r : cur + ", " + r);
    }

    /** 예약 칸 → "yyyy-MM-dd HH:mm" 목록. 형식 오류나 지난 일시는 예외 */
    private List<String> parseReservations() {
        List<String> out = new java.util.ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (String part : resField.getText().split("[,;\\n]")) {
            if (part.trim().isEmpty()) continue;
            LocalDateTime t = ScheduleText.parseDateTime(part, now);
            if (!t.isAfter(now)) throw new IllegalArgumentException("이미 지난 일시입니다: " + part.trim());
            String s = t.format(ScheduleText.DATE_TIME);
            if (!out.contains(s)) out.add(s);
        }
        java.util.Collections.sort(out);
        return out;
    }

    /** 예약 칸 아래: 해석 결과와 가장 빠른 예약까지 남은 시간, 지난 예약 안내 */
    private void updateResInfo() {
        String past = pastReservations.isEmpty() ? "" : "   ※ 실행되지 않고 지난 예약: " + String.join(", ", pastReservations) + " (저장하면 지워짐)";
        if (resField.getText().trim().isEmpty()) {
            resInfo.setForeground(pastReservations.isEmpty() ? Ui.MUTED : Ui.FAIL);
            resInfo.setText("특정 일시에 한 번만 자동 실행합니다. 실행 후 목록에서 지워집니다. (스케줄러가 켜져 있어야 함)" + past);
            return;
        }
        try {
            List<String> l = parseReservations();
            LocalDateTime first = BatchJob.parseReservation(l.get(0));
            resInfo.setForeground(Ui.OK);
            resInfo.setText("✔ " + l.size() + "건: " + String.join(", ", l) + "  · 가장 빠른 실행까지 " + untilText(first) + past);
        } catch (IllegalArgumentException e) {
            resInfo.setForeground(Ui.FAIL);
            resInfo.setText("✖ " + e.getMessage());
        }
    }

    /** 지금부터 t 까지 남은 시간: "3일 4시간 후", "25분 후" */
    static String untilText(LocalDateTime t) {
        long m = Math.max(0, java.time.Duration.between(LocalDateTime.now(), t).toMinutes());
        if (m < 60) return m + "분 후";
        if (m < 60 * 24) return (m / 60) + "시간 " + (m % 60) + "분 후";
        return (m / 1440) + "일 " + (m % 1440 / 60) + "시간 후";
    }

    /** 스케줄 입력란 아래에 변환된 크론, 검증 결과(초록 ✔/빨강 ✖), 다음 실행 시각 4개를 표시 */
    private void updateCronInfo() {
        String text = cronField.getText().trim();
        if (text.isEmpty()) {
            cronInfo.setForeground(Ui.MUTED);
            cronInfo.setText("비워 두면 반복 스케줄 없음 (수동·한 번 실행만, 복구 대상에서 제외)  ·  [스케줄 도우미…]로 쉽게 만들 수 있습니다");
            return;
        }
        try {
            String c = ScheduleText.toCron(text);
            CronExpression ce = CronExpression.parse(c, ctx.dowMode());
            List<LocalDateTime> next = ce.nextFires(LocalDateTime.now(), 4);
            String desc = ScheduleText.describe(c, ctx.dowMode());
            StringBuilder sb = new StringBuilder("✔ " + (ScheduleText.isCron(text) ? (desc != null ? desc : ce.describeInterval()) : "크론 " + c)
                    + " · 다음: ");
            for (int i = 0; i < next.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(next.get(i).format(Ui.SECOND));
            }
            cronInfo.setForeground(Ui.OK);
            cronInfo.setText(sb.toString());
        } catch (IllegalArgumentException e) {
            cronInfo.setForeground(Ui.FAIL);
            cronInfo.setText("<html>✖ " + e.getMessage().replace("\n", "<br>") + "</html>");
        }
    }

    /**
     * cURL 명령 또는 IntelliJ HTTP 요청(.http 형식)을 받아 Method·URL·파라미터·헤더·본문을 덮어쓴다 (ID·크론 등은 유지).
     * "curl" 로 시작하면 cURL, 아니면 .http 형식으로 해석한다. .http 에 요청이 여러 개면 첫 요청만 쓴다.
     */
    private void pasteCurl() {
        JTextArea ta = new JTextArea(12, 70);
        ta.setFont(Ui.mono());
        ta.setLineWrap(true);
        int r = JOptionPane.showConfirmDialog(this, new JScrollPane(ta),
                "cURL 또는 IntelliJ HTTP 요청 붙여넣기", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (r != JOptionPane.OK_OPTION || ta.getText().trim().isEmpty()) return;
        try {
            String text = ta.getText().trim();
            BatchJob parsed;
            if (text.regionMatches(true, 0, "curl", 0, 4)) {
                parsed = CurlParser.parse(text);
            } else {
                com.batchrunner.importer.HttpFileParser.Result hr = com.batchrunner.importer.HttpFileParser.parse(text);
                parsed = hr.jobs.get(0);
                if (hr.jobs.size() > 1) Ui.info(this, "요청이 " + hr.jobs.size() + "개 있어 첫 번째 요청만 넣었습니다.\n"
                        + "여러 개를 한꺼번에 등록하려면 목록 화면의 [IntelliJ HTTP] 가져오기를 쓰세요.");
            }
            collect();
            if (parsed.getTimeoutSec() > 0) work.setTimeoutSec(parsed.getTimeoutSec());   // .http 의 # @timeout
            work.setMethod(parsed.getMethod());
            work.setUrl(parsed.getUrl());
            work.getParams().clear();
            work.getParams().addAll(parsed.getParams());
            work.getHeaders().clear();
            work.getHeaders().addAll(parsed.getHeaders());
            work.setBody(parsed.getBody());
            work.setBodyMode(BatchJob.BODY_JSON);   // 붙여넣은 본문은 JSON 직접 입력으로 표시
            load();
            if (!parsed.getBody().isEmpty() && Json.validate(parsed.getBody()) == null) formatJson();
        } catch (IllegalArgumentException e) {
            Ui.error(this, "해석 실패: " + e.getMessage());
        }
    }

    private void formatJson() {
        String t = bodyArea.getText();
        if (t.trim().isEmpty()) return;
        try {
            if (t.contains("{{")) {
                Ui.info(this, "{{변수}} 가 포함된 경우 JSON 형식이 깨질 수 있어 따옴표 안의 변수만 정렬 가능합니다.");
            }
            bodyArea.setText(Json.pretty(t));
            bodyArea.setCaretPosition(0);
        } catch (IllegalArgumentException e) {
            Ui.error(this, "JSON 오류: " + e.getMessage());
        }
    }

    private void checkJson() {
        String t = bodyArea.getText();
        if (t.trim().isEmpty()) { Ui.info(this, "본문이 비어 있습니다."); return; }
        String err = Json.validate(t);
        if (err == null) Ui.info(this, "올바른 JSON 입니다.");
        else Ui.error(this, "JSON 오류: " + err);
    }

    private void preview() {
        collect();
        Ui.showText(this, "요청 미리보기 (기준 시각 = 지금)",
                HttpExecutor.prepare(work, ctx.config, LocalDateTime.now()).describe());
    }

    /**
     * 현재 입력값으로 즉시 1회 호출 (저장 전에도 가능). 대기열을 거치지 않고 별도 스레드(SwingWorker)에서
     * 실행해 화면이 멈추지 않게 한다. 실제 배치가 돌기 때문에 먼저 확인을 받는다.
     */
    private void testRun() {
        collect();
        if (work.getUrl().isEmpty()) { Ui.error(this, "URL을 입력하세요."); return; }
        if (!Ui.confirm(this, "실제 서버로 요청을 보냅니다. 배치가 실제로 실행됩니다.\n\n"
                + work.getMethod() + " " + HttpExecutor.prepare(work, ctx.config, LocalDateTime.now()).url + "\n\n계속할까요?")) return;
        final BatchJob snapshot = work.copy();
        setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.WAIT_CURSOR));
        new SwingWorker<ExecutionResult, Void>() {
            @Override protected ExecutionResult doInBackground() {
                return HttpExecutor.execute(snapshot, ctx.config, LocalDateTime.now());
            }
            @Override protected void done() {
                setCursor(null);
                try {
                    ExecutionResult r = get();
                    Ui.showText(JobEditorDialog.this, r.success ? "테스트 호출 - 성공" : "테스트 호출 - 실패", r.detail());
                } catch (Exception e) {
                    Ui.error(JobEditorDialog.this, e.toString());
                }
            }
        }.execute();
    }

    /** 검증(필수값, ID 중복, 크론 문법) 후 원본 객체에 반영하고 닫는다 */
    private void save() {
        collect();
        if (work.getId().isEmpty()) { Ui.error(this, "작업 ID를 입력하세요."); idField.requestFocus(); return; }
        if (work.getUrl().isEmpty()) { Ui.error(this, "URL을 입력하세요."); urlField.requestFocus(); return; }
        BatchJob dup = ctx.config.findJob(work.getId());
        if (dup != null && dup != original) { Ui.error(this, "같은 작업 ID가 이미 있습니다: " + work.getId()); return; }
        if (!work.getCron().isEmpty()) {
            String err;
            try {
                ScheduleText.toCron(cronField.getText());
                err = CronExpression.validate(work.getCron(), ctx.dowMode());
            } catch (IllegalArgumentException e) {
                err = e.getMessage();
            }
            if (err != null) { Ui.error(this, "스케줄 오류: " + err); cronField.requestFocus(); return; }
        } else if (work.isScheduleEnabled()) {
            Ui.error(this, "스케줄 자동 실행을 쓰려면 스케줄을 입력해야 합니다. (예: 매일 21:00)");
            return;
        }
        try {
            work.setReservations(parseReservations());
        } catch (IllegalArgumentException e) {
            Ui.error(this, "한 번 실행 일시 오류: " + e.getMessage());
            resField.requestFocus();
            return;
        }
        if (work.isGridBody()) {
            List<String> errors = new java.util.ArrayList<>();
            BodyGrid.toJsonText(work.getBodyFields(), errors);
            if (!errors.isEmpty()) { Ui.error(this, "본문 그리드 오류:\n" + String.join("\n", errors)); return; }
        }
        // 원본 객체에 반영 (대기열·스케줄러가 같은 객체를 참조하므로 교체하지 않고 값만 복사)
        original.setId(work.getId());
        original.setDescription(work.getDescription());
        original.setGroup(work.getGroup());
        original.setEnabled(work.isEnabled());
        original.setScheduleEnabled(work.isScheduleEnabled());
        original.setMethod(work.getMethod());
        original.setUrl(work.getUrl());
        original.setParams(work.getParams());
        original.setHeaders(work.getHeaders());
        original.setBody(work.getBody());
        original.setBodyMode(work.getBodyMode());
        original.setBodyFields(work.getBodyFields());
        original.setCron(work.getCron());
        original.setReservations(work.getReservations());
        original.setTimeoutSec(work.getTimeoutSec());
        original.setSuccessContains(work.getSuccessContains());
        original.setMemo(work.getMemo());
        saved = true;
        dispose();
        // 스케줄·예약이 있는데 스케줄러가 꺼져 있으면 실행되지 않으므로 켤지 묻는다
        boolean needs = original.isEnabled() && (original.isScheduleEnabled() || !original.getReservations().isEmpty());
        if (needs && !ctx.scheduler.isRunning()) {
            if (Ui.confirm(getOwner(), "스케줄러가 정지 상태라 " + (original.getReservations().isEmpty() ? "스케줄" : "예약한 일시")
                    + "에 자동 실행되지 않습니다.\n\n지금 스케줄러를 시작할까요?\n(스케줄 체크된 다른 작업들도 함께 자동 실행됩니다)")) {
                ctx.scheduler.start();
            }
        }
    }
}

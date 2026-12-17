package com.batchrunner.ui;

import com.batchrunner.core.CronExpression;
import com.batchrunner.core.ScheduleText;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 스케줄 도우미: 크론을 몰라도 "매일 / 평일 / 매주 요일 / 매월 날짜·말일 / 간격 / 한 번" 을 고르고
 * 시각만 넣으면 스케줄 문장(예: "매월 말일 23:30")과 크론을 만들어 준다.
 *
 * <pre>
 *   (•) 매일      ( ) 평일
 *   ( ) 매주   [월][화][수][목][금][토][일]
 *   ( ) 매월   일 [1, 15]  [ ] 말일
 *   ( ) 간격   [10] [분▼] 마다   시간대 [9]~[18]시 (비우면 하루 종일)
 *   ( ) 한 번  [2026-12-20 21:00]   ← 크론이 아니라 "한 번 실행" 예약으로 추가
 *   시각 [21:00]   (여러 개: 09:00, 18:00)
 *   미리보기: 크론 0 0 21 * * ? · 매일 21:00 · 다음 ...
 * </pre>
 * 결과: {@link #getScheduleText()} (반복 스케줄) 또는 {@link #getReservation()} (한 번 실행), 취소하면 둘 다 null.
 */
public class ScheduleHelperDialog extends JDialog {

    private static final String[] DAYS = {"월", "화", "수", "목", "금", "토", "일"};

    private final AppContext ctx;
    private final JRadioButton daily = new JRadioButton("매일", true);
    private final JRadioButton weekdays = new JRadioButton("평일 (월~금)");
    private final JRadioButton weekly = new JRadioButton("매주");
    private final JRadioButton monthly = new JRadioButton("매월");
    private final JRadioButton interval = new JRadioButton("간격");
    private final JRadioButton once = new JRadioButton("한 번만");
    private final JCheckBox[] dayBoxes = new JCheckBox[7];
    private final JTextField domField = new JTextField(10);
    private final JCheckBox lastDay = new JCheckBox("말일");
    private final JTextField everyField = new JTextField("10", 4);
    private final JComboBox<String> everyUnit = new JComboBox<>(new String[]{"분", "시간"});
    private final JTextField winFrom = new JTextField(3);
    private final JTextField winTo = new JTextField(3);
    private final JTextField onceField = new JTextField(16);
    private final JTextField timeField = new JTextField("21:00", 16);
    private final JLabel preview = new JLabel(" ");
    private final JLabel timeLabel = new JLabel("시각");

    private String scheduleText;
    private String reservation;

    public ScheduleHelperDialog(Window owner, AppContext ctx) {
        super(owner, "스케줄 도우미", ModalityType.APPLICATION_MODAL);
        this.ctx = ctx;
        onceField.setText(LocalDateTime.now().plusDays(1).withHour(21).withMinute(0).format(ScheduleText.DATE_TIME));
        build();
        update();
        pack();
        setLocationRelativeTo(owner);
    }

    public String getScheduleText() { return scheduleText; }
    public String getReservation() { return reservation; }

    private void build() {
        ButtonGroup g = new ButtonGroup();
        for (JRadioButton b : new JRadioButton[]{daily, weekdays, weekly, monthly, interval, once}) {
            g.add(b);
            b.addActionListener(e -> update());
        }
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(10, 12, 6, 12));
        GridBagConstraints c = new GridBagConstraints();
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(3, 3, 3, 3);
        int y = 0;

        row(form, c, y++, daily, flow(weekdays));
        JPanel days = flow();
        for (int i = 0; i < 7; i++) {
            dayBoxes[i] = new JCheckBox(DAYS[i], i == 0);
            dayBoxes[i].addActionListener(e -> { weekly.setSelected(true); update(); });
            days.add(dayBoxes[i]);
        }
        row(form, c, y++, weekly, days);
        lastDay.addActionListener(e -> { monthly.setSelected(true); update(); });
        JLabel domHint = new JLabel("일   예) 1  /  1, 15  /  1-5");
        domHint.setForeground(Ui.MUTED);
        row(form, c, y++, monthly, flow(domField, domHint, lastDay));
        JLabel winHint = new JLabel("시 (비우면 하루 종일)");
        winHint.setForeground(Ui.MUTED);
        row(form, c, y++, interval, flow(everyField, everyUnit, new JLabel("마다    시간대"), winFrom, new JLabel("~"), winTo, winHint));
        JLabel onceHint = new JLabel("예) 2026-12-20 21:00 / 내일 07:30  → '한 번 실행' 예약으로 추가");
        onceHint.setForeground(Ui.MUTED);
        row(form, c, y++, once, flow(onceField, onceHint));
        JLabel timeHint = new JLabel("예) 21:00 / 오후 9시 / 09:00, 18:00 (여러 개는 분이 같아야 함)");
        timeHint.setForeground(Ui.MUTED);
        row(form, c, y++, timeLabel, flow(timeField, timeHint));

        for (JTextField t : new JTextField[]{domField, everyField, winFrom, winTo, onceField, timeField}) {
            t.getDocument().addDocumentListener(new DocumentListener() {
                public void insertUpdate(DocumentEvent e) { autoSelect(t); update(); }
                public void removeUpdate(DocumentEvent e) { update(); }
                public void changedUpdate(DocumentEvent e) { update(); }
            });
        }
        everyUnit.addActionListener(e -> { interval.setSelected(true); update(); });

        JPanel south = new JPanel(new BorderLayout(4, 4));
        south.setBorder(BorderFactory.createEmptyBorder(0, 12, 8, 12));
        preview.setBorder(Ui.titled("미리보기"));
        south.add(preview, BorderLayout.CENTER);
        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        btns.add(Ui.button("확인", this::ok));
        btns.add(Ui.button("취소", this::dispose));
        south.add(btns, BorderLayout.SOUTH);

        JPanel root = new JPanel(new BorderLayout());
        root.add(form, BorderLayout.CENTER);
        root.add(south, BorderLayout.SOUTH);
        setContentPane(root);
        getRootPane().registerKeyboardAction(e -> dispose(),
                javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), JPanel.WHEN_IN_FOCUSED_WINDOW);
    }

    /** 입력란에 타이핑하면 해당 종류를 자동으로 선택 */
    private void autoSelect(JTextField t) {
        if (t == domField) monthly.setSelected(true);
        else if (t == everyField || t == winFrom || t == winTo) interval.setSelected(true);
        else if (t == onceField) once.setSelected(true);
    }

    private static JPanel flow(java.awt.Component... cs) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        for (java.awt.Component c : cs) p.add(c);
        return p;
    }

    private static void row(JPanel p, GridBagConstraints c, int y, java.awt.Component a, java.awt.Component b) {
        c.gridx = 0; c.gridy = y; c.weightx = 0;
        p.add(a, c);
        c.gridx = 1; c.weightx = 1;
        p.add(b, c);
    }

    /** 고른 내용 → 스케줄 문장 (한 번만이면 null) */
    private String buildText() {
        String times = timeField.getText().trim();
        if (daily.isSelected()) return "매일 " + times;
        if (weekdays.isSelected()) return "평일 " + times;
        if (weekly.isSelected()) {
            List<String> d = new ArrayList<>();
            for (int i = 0; i < 7; i++) if (dayBoxes[i].isSelected()) d.add(DAYS[i]);
            if (d.isEmpty()) throw new IllegalArgumentException("요일을 하나 이상 고르세요.");
            return "매주 " + String.join(",", d) + " " + times;
        }
        if (monthly.isSelected()) {
            String d = domField.getText().trim();
            String part = d.isEmpty() ? "" : d + "일";
            if (lastDay.isSelected()) part = part.isEmpty() ? "말일" : part + ", 말일";
            if (part.isEmpty()) throw new IllegalArgumentException("날짜를 입력하거나 '말일'을 체크하세요.");
            return "매월 " + part + " " + times;
        }
        if (interval.isSelected()) {
            String w = "";
            if (!winFrom.getText().trim().isEmpty() || !winTo.getText().trim().isEmpty()) {
                if (winFrom.getText().trim().isEmpty() || winTo.getText().trim().isEmpty()) throw new IllegalArgumentException("시간대는 시작과 끝을 모두 입력하세요.");
                w = winFrom.getText().trim() + "-" + winTo.getText().trim() + "시 ";
            }
            return w + everyField.getText().trim() + everyUnit.getSelectedItem() + "마다";
        }
        return null;
    }

    private void update() {
        boolean timeUsed = !interval.isSelected() && !once.isSelected();
        timeField.setEnabled(timeUsed);
        timeLabel.setEnabled(timeUsed);
        try {
            if (once.isSelected()) {
                LocalDateTime t = ScheduleText.parseDateTime(onceField.getText(), LocalDateTime.now());
                if (!t.isAfter(LocalDateTime.now())) throw new IllegalArgumentException("이미 지난 일시입니다: " + t.format(ScheduleText.DATE_TIME));
                ok("한 번 실행: " + t.format(ScheduleText.DATE_TIME) + " (" + JobEditorDialog.untilText(t) + ")");
                return;
            }
            String text = buildText();
            String cron = ScheduleText.toCron(text);
            CronExpression ce = CronExpression.parse(cron, ctx.dowMode());
            StringBuilder sb = new StringBuilder();
            List<LocalDateTime> next = ce.nextFires(LocalDateTime.now(), 3);
            for (LocalDateTime t : next) { if (sb.length() > 0) sb.append(", "); sb.append(t.format(Ui.SECOND)); }
            String desc = ScheduleText.describe(cron, ctx.dowMode());
            ok((desc == null ? text : desc) + "   ·   크론 " + cron + "   ·   다음: " + sb);
        } catch (IllegalArgumentException e) {
            preview.setForeground(Ui.FAIL);
            preview.setText("<html>✖ " + e.getMessage().replace("\n", "<br>") + "</html>");
        }
    }

    private void ok(String s) {
        preview.setForeground(Ui.OK);
        preview.setText("✔ " + s);
    }

    private void ok() {
        try {
            if (once.isSelected()) {
                LocalDateTime t = ScheduleText.parseDateTime(onceField.getText(), LocalDateTime.now());
                if (!t.isAfter(LocalDateTime.now())) throw new IllegalArgumentException("이미 지난 일시입니다.");
                reservation = t.format(ScheduleText.DATE_TIME);
            } else {
                String text = buildText();
                ScheduleText.toCron(text);   // 검증
                scheduleText = text;
            }
            dispose();
        } catch (IllegalArgumentException e) {
            Ui.error(this, e.getMessage());
        }
    }
}

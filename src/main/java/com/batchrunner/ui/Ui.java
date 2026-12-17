package com.batchrunner.ui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/** 여러 화면에서 쓰는 작은 UI 헬퍼 (버튼, 메시지 창, 날짜 파싱, 표 설정, 상태 색상). */
public final class Ui {
    public static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    public static final DateTimeFormatter SECOND = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    public static final Color OK = new Color(0x1B7F3B);
    public static final Color FAIL = new Color(0xC62828);
    public static final Color RUN = new Color(0x1565C0);
    public static final Color MUTED = new Color(0x777777);

    private Ui() { }

    public static Font mono() {
        return new Font(Font.MONOSPACED, Font.PLAIN, 13);
    }

    public static JButton button(String text, Runnable action) {
        JButton b = new JButton(text);
        b.addActionListener(e -> action.run());
        return b;
    }

    public static void info(Component parent, String msg) {
        JOptionPane.showMessageDialog(parent, msg, "알림", JOptionPane.INFORMATION_MESSAGE);
    }

    public static void error(Component parent, String msg) {
        JOptionPane.showMessageDialog(parent, msg, "오류", JOptionPane.ERROR_MESSAGE);
    }

    public static boolean confirm(Component parent, String msg) {
        return JOptionPane.showConfirmDialog(parent, msg, "확인", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION;
    }

    /** 긴 텍스트를 스크롤 가능한 창으로 보여준다. */
    public static void showText(Component parent, String title, String text) {
        JTextArea ta = new JTextArea(text);
        ta.setFont(mono());
        ta.setEditable(false);
        ta.setCaretPosition(0);
        JScrollPane sp = new JScrollPane(ta);
        sp.setPreferredSize(new Dimension(820, 520));
        JOptionPane.showMessageDialog(parent, sp, title, JOptionPane.PLAIN_MESSAGE);
    }

    /**
     * 사용자 입력 날짜 해석. 허용: yyyy-MM-dd HH:mm / yyyy-MM-dd HH:mm:ss / yyyy-MM-dd(00:00) / T 구분자
     *
     * @throws IllegalArgumentException 형식 오류
     */
    public static LocalDateTime parseDateTime(String s) {
        String t = s.trim().replace('T', ' ');
        try {
            if (t.length() == 16) return LocalDateTime.parse(t, MINUTE);
            if (t.length() == 19) return LocalDateTime.parse(t, SECOND);
            if (t.length() == 10) return LocalDateTime.parse(t + " 00:00", MINUTE);
        } catch (DateTimeParseException ignored) {
            // fall through
        }
        throw new IllegalArgumentException("날짜 형식이 잘못되었습니다 (yyyy-MM-dd HH:mm): " + s);
    }

    /** 열 너비 일괄 지정. 60 이하의 좁은 열(체크박스, 번호)은 최대 너비도 제한해 늘어나지 않게 한다 */
    public static void widths(JTable table, int... widths) {
        for (int i = 0; i < widths.length && i < table.getColumnCount(); i++) {
            TableColumn c = table.getColumnModel().getColumn(i);
            c.setPreferredWidth(widths[i]);
            if (widths[i] <= 60) c.setMaxWidth(widths[i] + 20);
        }
    }

    public static void setupTable(JTable table) {
        table.setRowHeight(24);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.setAutoCreateRowSorter(false);
    }

    private static final Color OK_BG = new Color(0xE8F5E9);
    private static final Color FAIL_BG = new Color(0xFFEBEE);
    private static final Color RUN_BG = new Color(0xE3F2FD);

    /**
     * "상태" 열 렌더러: 성공(녹색) / 실패(빨강) / 진행 중(파랑) 을 글자색 + 옅은 배경색 + 기호로 구분.
     * <pre>
     *   ● 성공        ✖ 실패        ▶ 진행 중 (12초)        … 대기 중        ○ 중지/건너뜀/제외
     * </pre>
     * 값(모델)은 기호 없는 한글 상태명이고, 기호는 그릴 때만 붙인다 (정렬·비교에 영향 없음).
     * 예전 버전 설정 파일에 저장된 "실행중"/"대기열" 도 같은 색으로 보인다.
     */
    public static DefaultTableCellRenderer statusRenderer() {
        return new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean focus, int r, int c) {
                // 이전 셀에서 지정한 색이 남지 않도록 먼저 초기화 (null = 표 기본색 사용)
                setForeground(null);
                setBackground(null);
                Component comp = super.getTableCellRendererComponent(t, v, sel, focus, r, c);
                String s = v == null ? "" : v.toString();
                String mark = "";
                Color fg = null, bg = null;
                boolean bold = false;
                if (s.startsWith("성공")) { mark = "● "; fg = OK; bg = OK_BG; bold = true; }
                else if (s.startsWith("실패") || s.startsWith("오류")) { mark = "✖ "; fg = FAIL; bg = FAIL_BG; bold = true; }
                else if (s.startsWith("진행") || s.startsWith("실행중")) { mark = "▶ "; fg = RUN; bg = RUN_BG; bold = true; }
                else if (s.startsWith("대기 중") || s.startsWith("대기열")) { mark = "… "; fg = RUN; }
                else if (s.startsWith("제외") || s.startsWith("건너뜀") || s.startsWith("중지")) { mark = "○ "; fg = MUTED; }
                if (!s.isEmpty()) setText(mark + s);
                if (!sel) {
                    if (fg != null) comp.setForeground(fg);
                    if (bg != null) comp.setBackground(bg);
                }
                setFont(t.getFont().deriveFont(bold ? Font.BOLD : Font.PLAIN));
                return comp;
            }
        };
    }

    public static javax.swing.border.Border titled(String title) {
        return BorderFactory.createCompoundBorder(BorderFactory.createTitledBorder(title), BorderFactory.createEmptyBorder(4, 6, 6, 6));
    }
}

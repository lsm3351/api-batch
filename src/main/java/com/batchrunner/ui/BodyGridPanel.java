package com.batchrunner.ui;

import com.batchrunner.core.BodyGrid;
import com.batchrunner.model.KeyValue;

import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;

/**
 * 본문(Body) 그리드 입력: [사용 | 키 (경로) | 타입 | 값] 표 + 오른쪽에 조립될 JSON 미리보기.
 *
 * <p>파라미터 탭과 같은 방식으로 한 줄에 값 하나씩 넣으면, 실행할 때 {@link BodyGrid#build} 가
 * JSON 객체로 조립해 보낸다. 미리보기는 변수를 치환하지 않은 상태로 보여준다.
 * 전달받은 List 를 직접 수정한다 (KeyValuePanel 과 같은 방식).
 */
public class BodyGridPanel extends JPanel {

    private List<KeyValue> rows;
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JTextArea previewArea = new JTextArea();
    private final JLabel status = new JLabel(" ");

    public BodyGridPanel(List<KeyValue> rows) {
        super(new BorderLayout(4, 4));
        this.rows = rows;
        Ui.setupTable(table);
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        Ui.widths(table, 40, 200, 90, 300);

        // 타입 열: 콤보 박스로 선택 (화면에는 한글 이름, 저장은 코드)
        JComboBox<String> typeBox = new JComboBox<>();
        for (String t : BodyGrid.TYPES) typeBox.addItem(BodyGrid.label(t));
        table.getColumnModel().getColumn(2).setCellEditor(new DefaultCellEditor(typeBox));
        table.setToolTipText("<html>키 경로: option.mode → 중첩 객체 / items[0].code → 배열 안 객체 / tags[] → 배열에 추가"
                + "<br>목록: A01, A02 → [\"A01\",\"A02\"]   숫자 목록: 1, 2 → [1,2]   JSON: {\"a\":1} 그대로"
                + "<br>자동: true/false/숫자/null/JSON 이면 그 타입, 아니면 문자열</html>");

        previewArea.setFont(Ui.mono());
        previewArea.setEditable(false);
        previewArea.setTabSize(2);
        JPanel previewPanel = new JPanel(new BorderLayout(2, 2));
        JLabel pl = new JLabel("실행 시 보낼 JSON (변수는 실행할 때 치환)");
        pl.setForeground(Ui.MUTED);
        previewPanel.add(pl, BorderLayout.NORTH);
        previewPanel.add(new JScrollPane(previewArea), BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(table), previewPanel);
        split.setResizeWeight(0.62);
        split.setBorder(BorderFactory.createEmptyBorder());
        add(split, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        buttons.add(Ui.button("+ 추가", this::addRow));
        buttons.add(Ui.button("- 삭제", () -> {
            stopEditing();
            int[] sel = table.getSelectedRows();
            for (int i = sel.length - 1; i >= 0; i--) this.rows.remove(sel[i]);
            changed();
        }));
        buttons.add(Ui.button("↑", () -> move(-1)));
        buttons.add(Ui.button("↓", () -> move(1)));
        status.setForeground(Ui.MUTED);
        buttons.add(status);
        add(buttons, BorderLayout.SOUTH);
        updatePreview();
    }

    /** 다른 목록으로 교체 (JSON → 그리드 전환 시) */
    public void setRows(List<KeyValue> rows) {
        stopEditing();
        this.rows = rows;
        changed();
    }

    public List<KeyValue> getRows() { return rows; }

    public void stopEditing() {
        if (table.isEditing()) table.getCellEditor().stopCellEditing();
    }

    private void addRow() {
        stopEditing();
        rows.add(KeyValue.typed("", BodyGrid.STRING, ""));
        changed();
        int r = rows.size() - 1;
        table.setRowSelectionInterval(r, r);
        table.editCellAt(r, 1);
        if (table.getEditorComponent() != null) table.getEditorComponent().requestFocusInWindow();
    }

    private void move(int dir) {
        stopEditing();
        int r = table.getSelectedRow();
        int to = r + dir;
        if (r < 0 || to < 0 || to >= rows.size()) return;
        KeyValue kv = rows.remove(r);
        rows.add(to, kv);
        changed();
        table.setRowSelectionInterval(to, to);
    }

    private void changed() {
        model.fireTableDataChanged();
        updatePreview();
    }

    /** 오른쪽 미리보기와 아래 상태줄 갱신 */
    private void updatePreview() {
        List<String> errors = new ArrayList<>();
        String json = BodyGrid.toJsonText(rows, errors);
        previewArea.setText(json.isEmpty() ? "(사용 체크된 줄이 없으면 본문 없이 보냅니다)" : json);
        previewArea.setCaretPosition(0);
        if (errors.isEmpty()) {
            status.setForeground(Ui.MUTED);
            status.setText("키 경로: a.b = 중첩 객체 · items[0].code = 배열 안 객체 · tags[] = 배열에 추가 (표에 마우스를 올리면 도움말)");
        } else {
            status.setForeground(Ui.FAIL);
            status.setText("✖ " + String.join(" / ", errors));
        }
    }

    private class Model extends AbstractTableModel {
        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return 4; }
        @Override public String getColumnName(int c) {
            return c == 0 ? "사용" : c == 1 ? "키 (경로)" : c == 2 ? "타입" : "값";
        }
        @Override public Class<?> getColumnClass(int c) { return c == 0 ? Boolean.class : String.class; }
        @Override public boolean isCellEditable(int r, int c) { return true; }

        @Override
        public Object getValueAt(int r, int c) {
            KeyValue kv = rows.get(r);
            switch (c) {
                case 0: return kv.isEnabled();
                case 1: return kv.getKey();
                case 2: return BodyGrid.label(kv.getType());
                default: return kv.getValue();
            }
        }

        @Override
        public void setValueAt(Object v, int r, int c) {
            KeyValue kv = rows.get(r);
            String s = v == null ? "" : v.toString();
            if (c == 0) kv.setEnabled(Boolean.TRUE.equals(v));
            else if (c == 1) kv.setKey(s);
            else if (c == 2) kv.setType(BodyGrid.fromLabel(s));
            else kv.setValue(s);
            fireTableRowsUpdated(r, r);
            updatePreview();
        }
    }
}

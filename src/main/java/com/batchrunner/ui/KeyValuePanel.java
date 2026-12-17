package com.batchrunner.ui;

import com.batchrunner.model.KeyValue;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.List;

/**
 * [사용 | 이름 | 값] 편집 표 + 추가/삭제 버튼. 헤더, 파라미터, 환경 변수, 공통 헤더 편집에 공용으로 쓴다.
 * 전달받은 List 를 직접 수정하므로(복사하지 않음) 호출 측 객체에 즉시 반영된다.
 * 값이 바뀔 때마다 onChange 콜백이 호출된다 (환경 변수 탭은 여기서 바로 저장).
 */
public class KeyValuePanel extends JPanel {

    private final List<KeyValue> rows;
    private final Model model;
    private final JTable table;
    private Runnable onChange = () -> { };

    public KeyValuePanel(List<KeyValue> rows, String keyLabel, String valueLabel) {
        super(new BorderLayout(4, 4));
        this.rows = rows;
        // 주의: JTable 은 생성 시점에 열 제목을 읽으므로 라벨을 먼저 넣은 모델로 표를 만들어야 한다
        this.model = new Model(keyLabel, valueLabel);
        this.table = new JTable(model);
        Ui.setupTable(table);
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        Ui.widths(table, 40, 220, 480);
        add(new JScrollPane(table), BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        buttons.add(Ui.button("+ 추가", () -> {
            stopEditing();
            rows.add(new KeyValue("", ""));
            model.fireTableDataChanged();
            int r = rows.size() - 1;
            table.setRowSelectionInterval(r, r);
            table.editCellAt(r, 1);
            table.getEditorComponent().requestFocusInWindow();
            onChange.run();
        }));
        buttons.add(Ui.button("- 삭제", () -> {
            stopEditing();
            int[] sel = table.getSelectedRows();
            for (int i = sel.length - 1; i >= 0; i--) rows.remove(sel[i]);
            model.fireTableDataChanged();
            onChange.run();
        }));
        buttons.setBorder(BorderFactory.createEmptyBorder());
        add(buttons, BorderLayout.SOUTH);
    }

    public void setOnChange(Runnable r) { this.onChange = r; }

    public void stopEditing() {
        if (table.isEditing()) table.getCellEditor().stopCellEditing();
    }

    public void refresh() {
        model.fireTableDataChanged();
    }

    private class Model extends AbstractTableModel {
        private final String keyLabel, valueLabel;

        Model(String keyLabel, String valueLabel) {
            this.keyLabel = keyLabel;
            this.valueLabel = valueLabel;
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return 3; }
        @Override public String getColumnName(int c) { return c == 0 ? "사용" : c == 1 ? keyLabel : valueLabel; }
        @Override public Class<?> getColumnClass(int c) { return c == 0 ? Boolean.class : String.class; }
        @Override public boolean isCellEditable(int r, int c) { return true; }

        @Override
        public Object getValueAt(int r, int c) {
            KeyValue kv = rows.get(r);
            return c == 0 ? kv.isEnabled() : c == 1 ? kv.getKey() : kv.getValue();
        }

        @Override
        public void setValueAt(Object v, int r, int c) {
            KeyValue kv = rows.get(r);
            if (c == 0) kv.setEnabled(Boolean.TRUE.equals(v));
            else if (c == 1) kv.setKey(v == null ? "" : v.toString());
            else kv.setValue(v == null ? "" : v.toString());
            fireTableRowsUpdated(r, r);
            onChange.run();
        }
    }
}

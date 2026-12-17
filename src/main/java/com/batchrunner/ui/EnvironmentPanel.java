package com.batchrunner.ui;

import com.batchrunner.core.VariableResolver;
import com.batchrunner.importer.HttpFileParser;
import com.batchrunner.importer.PostmanImporter;
import com.batchrunner.model.KeyValue;
import com.batchrunner.util.Json;

import javax.swing.BorderFactory;
import javax.swing.JFileChooser;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * "환경 변수 · 공통 헤더" 탭.
 * <ul>
 *   <li>환경 변수: Postman Environment 와 같은 개념. 서버 주소(baseUrl), 토큰 등을 한 곳에서 관리하고
 *       작업에서는 {{baseUrl}} 처럼 참조 → 개발/운영 서버 전환 시 값만 바꾸면 된다.</li>
 *   <li>공통 헤더: 모든 작업 요청에 자동으로 붙는 헤더 (인증 토큰 등). 작업에 같은 헤더가 있으면 작업 값 우선.</li>
 * </ul>
 * 표를 수정하면 즉시 저장된다.
 */
public class EnvironmentPanel extends JPanel {

    public EnvironmentPanel(AppContext ctx) {
        super(new BorderLayout(4, 4));
        setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        KeyValuePanel vars = new KeyValuePanel(ctx.config.getVariables(), "변수명", "값");
        vars.setOnChange(ctx::save);
        JPanel varBox = new JPanel(new BorderLayout());
        varBox.setBorder(Ui.titled("환경 변수 — URL·헤더·파라미터·본문에서 {{변수명}} 으로 사용 (예: baseUrl = http://10.0.0.1:8080)"));
        varBox.add(vars, BorderLayout.CENTER);
        JPanel varBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        varBtns.add(Ui.button("Postman Environment 가져오기", () -> {
            JFileChooser fc = new JFileChooser();
            fc.setFileFilter(new FileNameExtensionFilter("JSON 파일", "json"));
            if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
            try {
                String text = new String(Files.readAllBytes(fc.getSelectedFile().toPath()), StandardCharsets.UTF_8);
                List<KeyValue> in = PostmanImporter.importEnvironmentValues(Json.obj(Json.parse(text)));
                int add = 0, upd = 0;
                for (KeyValue kv : in) {
                    KeyValue found = null;
                    for (KeyValue v : ctx.config.getVariables()) if (v.getKey().equals(kv.getKey())) found = v;
                    if (found == null) { ctx.config.getVariables().add(kv); add++; }
                    else { found.setValue(kv.getValue()); upd++; }
                }
                vars.refresh();
                ctx.save();
                Ui.info(this, "변수 추가 " + add + "건, 값 갱신 " + upd + "건");
            } catch (Exception e) {
                Ui.error(this, "가져오기 실패: " + e.getMessage());
            }
        }));
        // IntelliJ 환경 파일(http-client.env.json): 환경(dev/prod 등)을 골라 그 값으로 변수를 추가·갱신
        varBtns.add(Ui.button("IntelliJ 환경 파일 가져오기", () -> {
            JFileChooser fc = new JFileChooser();
            fc.setDialogTitle("http-client.env.json 또는 http-client.private.env.json 선택");
            fc.setFileFilter(new FileNameExtensionFilter("JSON 파일", "json"));
            if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
            try {
                String text = new String(Files.readAllBytes(fc.getSelectedFile().toPath()), StandardCharsets.UTF_8);
                java.util.Map<String, List<KeyValue>> envs = HttpFileParser.parseEnvironments(text);
                String env = envs.keySet().iterator().next();
                if (envs.size() > 1) {
                    Object pick = javax.swing.JOptionPane.showInputDialog(this, "가져올 환경을 고르세요", "IntelliJ 환경 파일",
                            javax.swing.JOptionPane.QUESTION_MESSAGE, null, envs.keySet().toArray(), env);
                    if (pick == null) return;
                    env = pick.toString();
                }
                int add = 0, upd = 0;
                for (KeyValue kv : envs.get(env)) {
                    KeyValue found = null;
                    for (KeyValue v : ctx.config.getVariables()) if (v.getKey().equals(kv.getKey())) found = v;
                    if (found == null) { ctx.config.getVariables().add(kv); add++; }
                    else { found.setValue(kv.getValue()); upd++; }
                }
                vars.refresh();
                ctx.save();
                Ui.info(this, "환경 '" + env + "' 에서 변수 추가 " + add + "건, 값 갱신 " + upd + "건");
            } catch (Exception e) {
                Ui.error(this, "가져오기 실패: " + e.getMessage());
            }
        }));
        varBox.add(varBtns, BorderLayout.NORTH);

        KeyValuePanel headers = new KeyValuePanel(ctx.config.getCommonHeaders(), "헤더", "값");
        headers.setOnChange(ctx::save);
        JPanel hdrBox = new JPanel(new BorderLayout());
        hdrBox.setBorder(Ui.titled("공통 헤더 — 모든 작업 요청에 추가 (작업에 같은 헤더가 있으면 작업 값 우선). 예: Authorization = Bearer {{token}}"));
        hdrBox.add(headers, BorderLayout.CENTER);

        JTextArea help = new JTextArea(VariableResolver.help());
        help.setFont(Ui.mono());
        help.setEditable(false);
        help.setBackground(getBackground());
        JScrollPane helpSp = new JScrollPane(help);
        helpSp.setBorder(Ui.titled("변수 도움말"));

        JSplitPane top = new JSplitPane(JSplitPane.VERTICAL_SPLIT, varBox, hdrBox);
        top.setResizeWeight(0.55);
        JSplitPane all = new JSplitPane(JSplitPane.VERTICAL_SPLIT, top, helpSp);
        all.setResizeWeight(0.72);
        add(all, BorderLayout.CENTER);
    }
}

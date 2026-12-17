package com.batchrunner.ui;

import com.batchrunner.core.ResponseAnalyzer;
import com.batchrunner.model.AppConfig;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;

/**
 * "설정" 탭: 순차 실행 옵션(대기, 재시도, 실패 시 중단), 타임아웃, SSL, 크론 요일 기준, 복구 회차 제한,
 * 성공/실패 판정(응답 본문 분석, 키워드, 판단 불가 시 처리, 판정 테스트).
 * [적용 및 저장]을 눌러야 반영된다. 실행 중인 대기열에도 다음 항목부터 바로 적용된다.
 */
public class SettingsPanel extends JPanel {

    public SettingsPanel(AppContext ctx) {
        super(new BorderLayout());
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        AppConfig.Settings s = ctx.config.getSettings();

        JSpinner delay = new JSpinner(new SpinnerNumberModel(s.delayBetweenMs, 0, 600000, 500));
        JCheckBox stop = new JCheckBox("실패하면 같은 묶음(한 번에 실행한 목록)의 나머지 작업 건너뛰기", s.stopOnFailure);
        JSpinner retry = new JSpinner(new SpinnerNumberModel(s.retryCount, 0, 10, 1));
        JSpinner retryDelay = new JSpinner(new SpinnerNumberModel(s.retryDelaySec, 0, 3600, 1));
        JSpinner timeout = new JSpinner(new SpinnerNumberModel(s.defaultTimeoutSec, 1, 86400, 10));
        JSpinner connect = new JSpinner(new SpinnerNumberModel(s.connectTimeoutSec, 1, 300, 1));
        JCheckBox ssl = new JCheckBox("HTTPS 인증서 검증 무시 (사내 자체서명 인증서용)", s.ignoreSsl);
        JComboBox<String> dow = new JComboBox<>(new String[]{"QUARTZ (요일 1=일 … 7=토)", "SPRING (요일 0,7=일 1=월 … 6=토)"});
        dow.setSelectedIndex("SPRING".equalsIgnoreCase(s.dowMode) ? 1 : 0);
        JSpinner maxRuns = new JSpinner(new SpinnerNumberModel(s.maxRunsPerJob, 1, 100000, 100));

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(Ui.titled("실행 설정"));
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(5, 5, 5, 5);
        g.anchor = GridBagConstraints.WEST;
        int y = 0;
        row(form, g, y++, "작업 간 대기(ms)", delay, "순차 실행 시 한 작업이 끝나고 다음 작업까지 대기");
        row(form, g, y++, "실패 처리", stop, "");
        row(form, g, y++, "실패 시 재시도 횟수", retry, "0 = 재시도 안 함");
        row(form, g, y++, "재시도 대기(초)", retryDelay, "");
        row(form, g, y++, "기본 응답 타임아웃(초)", timeout, "작업별 타임아웃이 0 이면 이 값 사용 (배치가 오래 걸리면 넉넉히)");
        row(form, g, y++, "연결 타임아웃(초)", connect, "");
        row(form, g, y++, "SSL", ssl, "");
        row(form, g, y++, "크론 요일 숫자 기준", dow, "6~7자리 크론에 적용 (5자리 Unix 크론은 항상 0=일). MON-FRI 같은 이름은 둘 다 동일");
        row(form, g, y++, "복구 시 작업당 최대 회차", maxRuns, "'누락된 모든 회차' 모드에서 짧은 주기 작업 폭주 방지");

        // ---- 성공/실패 판정 ----
        JCheckBox analyze = new JCheckBox("HTTP 2xx 응답의 본문을 분석해 성공/실패 판정", s.analyzeBody);
        JTextField okWords = new JTextField(s.successKeywords, 60);
        JTextField failWords = new JTextField(s.failureKeywords, 60);
        JCheckBox unknownFail = new JCheckBox("본문으로 판단할 수 없으면 실패로 처리 (끄면 HTTP 2xx 기준으로 성공)", s.unknownAsFailure);

        JPanel judge = new JPanel(new GridBagLayout());
        judge.setBorder(Ui.titled("성공/실패 판정"));
        int jy = 0;
        row(judge, g, jy++, "본문 분석", analyze, "");
        row(judge, g, jy++, "성공 키워드", okWords, "");
        row(judge, g, jy++, "실패 키워드", failWords, "");
        row(judge, g, jy++, "판단 불가 시", unknownFail, "");
        JLabel rule = new JLabel("<html>판정 순서: ① HTTP 2xx 가 아니면 실패 → ② 작업에 '성공 판단 문자열'이 있으면 그것만 확인 → "
                + "③ JSON 이면 status·result·code·success·…Yn·exitStatus 같은 상태 필드와 error 필드, 없으면 message 필드를 봄. "
                + "JSON 이 아니면 본문 전체에서 단어를 찾음.<br>"
                + "실패 신호가 하나라도 있으면 실패. 영문 4자 이상 키워드는 앞부분 일치(FAIL → FAILED), 한글은 포함 여부. "
                + "'비정상'·'미완료'처럼 실패 키워드에 걸린 단어는 성공으로 보지 않습니다.</html>");
        rule.setForeground(Ui.MUTED);
        g.gridy = jy++;
        g.gridx = 0;
        g.gridwidth = 3;
        judge.add(rule, g);
        g.gridwidth = 1;
        JPanel judgeBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        judgeBtns.add(Ui.button("키워드 기본값으로", () -> {
            okWords.setText(AppConfig.Settings.DEFAULT_SUCCESS_KEYWORDS);
            failWords.setText(AppConfig.Settings.DEFAULT_FAILURE_KEYWORDS);
        }));
        judgeBtns.add(Ui.button("응답 예시로 판정 테스트", () -> testJudgement(okWords.getText(), failWords.getText())));
        g.gridy = jy;
        g.gridx = 1;
        judge.add(judgeBtns, g);

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT));
        btns.add(Ui.button("적용 및 저장", () -> {
            s.analyzeBody = analyze.isSelected();
            s.successKeywords = okWords.getText().trim();
            s.failureKeywords = failWords.getText().trim();
            s.unknownAsFailure = unknownFail.isSelected();
            s.delayBetweenMs = (Integer) delay.getValue();
            s.stopOnFailure = stop.isSelected();
            s.retryCount = (Integer) retry.getValue();
            s.retryDelaySec = (Integer) retryDelay.getValue();
            s.defaultTimeoutSec = (Integer) timeout.getValue();
            s.connectTimeoutSec = (Integer) connect.getValue();
            s.ignoreSsl = ssl.isSelected();
            s.dowMode = dow.getSelectedIndex() == 1 ? "SPRING" : "QUARTZ";
            s.maxRunsPerJob = (Integer) maxRuns.getValue();
            ctx.fireJobsChanged();
            Ui.info(this, "저장했습니다.");
        }));
        JLabel path = new JLabel("  설정 파일: " + ctx.store.getConfigFile() + "     로그: " + ctx.store.getLogDir());
        path.setForeground(Ui.MUTED);
        btns.add(path);

        JPanel wrap = new JPanel(new BorderLayout(0, 8));
        wrap.add(form, BorderLayout.NORTH);
        wrap.add(judge, BorderLayout.CENTER);
        wrap.add(btns, BorderLayout.SOUTH);
        add(wrap, BorderLayout.NORTH);
    }

    /**
     * 응답 본문 예시를 붙여넣어 지금 입력된 키워드로 어떻게 판정되는지 확인하는 창.
     * (HTTP 2xx 를 받았다고 가정. 저장하지 않아도 입력란의 키워드로 바로 시험)
     */
    private void testJudgement(String okWords, String failWords) {
        JTextArea sample = new JTextArea("{\"resultCode\":\"0000\",\"status\":\"FAILED\",\"message\":\"배치 처리 중 오류\"}", 12, 70);
        sample.setFont(Ui.mono());
        JPanel p = new JPanel(new BorderLayout(4, 4));
        p.add(new JLabel("응답 본문을 붙여넣으세요 (HTTP 2xx 응답이라고 가정합니다)"), BorderLayout.NORTH);
        p.add(new JScrollPane(sample), BorderLayout.CENTER);
        if (JOptionPane.showConfirmDialog(this, p, "판정 테스트", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE)
                != JOptionPane.OK_OPTION) return;
        ResponseAnalyzer.Analysis a = new ResponseAnalyzer(okWords, failWords).analyze(sample.getText());
        String verdict = a.verdict == ResponseAnalyzer.Verdict.SUCCESS ? "성공"
                : a.verdict == ResponseAnalyzer.Verdict.FAILED ? "실패" : "판단 불가 (설정에 따라 성공 또는 실패)";
        Ui.info(this, "판정: " + verdict + "\n근거: " + a.reason);
    }

    private static void row(JPanel p, GridBagConstraints g, int y, String label, java.awt.Component c, String hint) {
        g.gridy = y;
        g.gridx = 0;
        p.add(new JLabel(label), g);
        g.gridx = 1;
        p.add(c, g);
        g.gridx = 2;
        JLabel h = new JLabel(hint);
        h.setForeground(Ui.MUTED);
        p.add(h, g);
    }
}

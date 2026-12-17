package com.batchrunner.ui;

import com.batchrunner.core.ExecutionResult;
import com.batchrunner.core.HttpExecutor;
import com.batchrunner.core.RunItem;
import com.batchrunner.model.BatchJob;
import com.batchrunner.util.Json;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.time.LocalDateTime;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * "배치 작업" 탭 아래쪽 실행 상세 창: [IN (요청)] [OUT (응답)] [실행 로그] 탭.
 *
 * <ul>
 *   <li>표에서 작업을 고르면 그 작업의 이번 실행(프로그램을 켠 뒤 마지막 실행) 요청·응답 원문을 보여준다.
 *       아직 실행하지 않은 작업은 IN 에 "지금 실행하면 보낼 요청" 미리보기, OUT 에 저장된 최근 결과를 보여준다.</li>
 *   <li>"실행 중인 작업 자동 표시"가 켜져 있으면 순차 실행 중 지금 호출 중인 작업으로 자동 전환된다.</li>
 *   <li>실행 로그: 대기열 등록·시작·종료(판정)·재시도·스케줄러(예약 실행 포함) 로그를 시간순으로 쌓는다.</li>
 * </ul>
 * 이전 날짜의 원문은 logs\detail-yyyyMMdd.log 에 남아 있다.
 */
public class RunDetailPanel extends JPanel {

    private final AppContext ctx;
    private final JLabel title = new JLabel(" ");
    private final JTextArea in = area();
    private final JTextArea out = area();
    private final JTextArea log = area();
    private final JTabbedPane tabs = new JTabbedPane();
    private final JCheckBox follow = new JCheckBox("실행 중인 작업 자동 표시", true);
    /** 작업별 이번 실행의 마지막 실행 항목 (프로그램을 켠 뒤) */
    private final Map<BatchJob, RunItem> lastItem = new IdentityHashMap<>();
    private BatchJob shown;

    public RunDetailPanel(AppContext ctx) {
        super(new BorderLayout(0, 2));
        this.ctx = ctx;
        setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));

        JPanel head = new JPanel(new BorderLayout());
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        head.add(title, BorderLayout.CENTER);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        right.add(follow);
        right.add(Ui.button("로그 지우기", () -> log.setText("")));
        head.add(right, BorderLayout.EAST);
        add(head, BorderLayout.NORTH);

        tabs.addTab("IN (요청)", new JScrollPane(in));
        tabs.addTab("OUT (응답)", new JScrollPane(out));
        tabs.addTab("실행 로그", new JScrollPane(log));
        add(tabs, BorderLayout.CENTER);

        ctx.addRunListener(new AppContext.RunListener() {
            @Override public void queued(List<RunItem> items) {
                append(items.size() + "건 대기열 등록 (" + items.get(0).source + ")");
                for (RunItem i : items) lastItem.put(i.job, i);
                if (shown != null && lastItem.containsKey(shown)) render();
            }
            @Override public void changed(RunItem item) {
                if (item == null) { append("대기열 처리 완료"); return; }
                lastItem.put(item.job, item);
                if (item.status == RunItem.Status.RUNNING) {
                    append("시작  " + item.job.getId() + "  (기준 " + item.baseTime.format(Ui.SECOND) + ", " + item.source + ")");
                    if (follow.isSelected()) { showJob(item.job); return; }
                } else if (item.isFinished()) {
                    append(item.statusLabel() + "  " + item.job.getId()
                            + (item.result != null ? "  " + item.result.elapsedMs + "ms  " + item.result.judgement : "")
                            + (item.note.isEmpty() ? "" : "  " + item.note));
                }
                if (item.job == shown) render();
            }
            @Override public void log(String msg) { append(msg); }
        });
        // 스케줄러 로그(예약 실행, 회차 등록 등)도 함께 보여준다. 줄 앞에 시각이 이미 붙어 있다
        ctx.scheduler.onLog(line -> SwingUtilities.invokeLater(() -> appendRaw(line.replaceFirst("  ", "  [스케줄러] "))));
        showJob(null);
    }

    private static JTextArea area() {
        JTextArea t = new JTextArea();
        t.setEditable(false);
        t.setFont(Ui.mono());
        t.setTabSize(4);
        return t;
    }

    /** 표에서 고른 작업을 보여준다 (null = 선택 없음) */
    public void showJob(BatchJob job) {
        shown = job;
        render();
    }

    private void render() {
        if (shown == null) {
            title.setText("작업을 선택하거나 실행하면 요청(IN)·응답(OUT)이 여기에 표시됩니다.");
            in.setText("");
            out.setText("");
            return;
        }
        BatchJob j = shown;
        RunItem it = lastItem.get(j);
        if (it == null) {
            title.setText(j.getId() + "  —  이번 실행 기록 없음" + (j.getLastResult().isEmpty() ? "" : "  (최근 결과: " + j.getLastResult() + "  " + j.getLastRunAt() + ")"));
            setText(in, "※ 아직 실행하지 않았습니다. 지금 실행하면 보낼 요청 (기준 시각 = 지금)\n\n"
                    + HttpExecutor.prepare(j, ctx.config, LocalDateTime.now()).describe());
            setText(out, j.getLastResult().isEmpty() ? "실행 기록이 없습니다."
                    : "이번 실행 기록이 없어 저장된 최근 결과만 표시합니다.\n\n"
                    + "최근 실행: " + j.getLastRunAt() + "\n결과: " + j.getLastResult() + "\n판정: " + j.getLastJudgement()
                    + "\n\n(응답 원문은 logs\\detail-yyyyMMdd.log 에 있습니다)");
            return;
        }
        title.setText(j.getId() + "  —  " + it.statusText() + "  ·  " + it.source + "  ·  기준 " + it.baseTime.format(Ui.SECOND)
                + (it.result != null ? "  ·  " + it.result.judgement : ""));
        ExecutionResult r = it.result;
        if (r == null) {
            setText(in, (it.status == RunItem.Status.RUNNING ? "※ 호출 중 — 보낸 요청" : "※ " + it.statusText() + " — 보낼 요청") + "\n\n"
                    + HttpExecutor.prepare(j, ctx.config, it.baseTime).describe());
            setText(out, it.status == RunItem.Status.RUNNING ? "응답 기다리는 중… (" + it.statusText() + ")"
                    : it.isFinished() ? it.statusText() + (it.note.isEmpty() ? "" : "\n" + it.note) : "아직 실행 전입니다 (" + it.statusText() + ")");
            return;
        }
        StringBuilder sb = new StringBuilder(r.requestLine).append('\n');
        if (!r.requestHeaders.isEmpty()) sb.append(r.requestHeaders);
        if (!r.requestBody.isEmpty()) sb.append('\n').append(pretty(r.requestBody)).append('\n');
        setText(in, sb.toString());
        StringBuilder o = new StringBuilder();
        o.append(r.success ? "● 성공" : "✖ 실패").append("   HTTP ").append(r.statusCode < 0 ? "-" : String.valueOf(r.statusCode))
                .append("   ").append(r.elapsedMs).append("ms").append(r.attempts > 1 ? "   시도 " + r.attempts + "회" : "").append('\n');
        if (!r.judgement.isEmpty()) o.append("판정: ").append(r.judgement).append('\n');
        if (!r.error.isEmpty() && !r.judgement.contains(r.error)) o.append("오류: ").append(r.error).append('\n');
        if (!r.responseHeaders.isEmpty()) o.append('\n').append(r.responseHeaders);
        o.append('\n').append(pretty(r.responseBody == null ? "" : r.responseBody));
        setText(out, o.toString());
    }

    /** JSON 이면 보기 좋게 정렬, 아니면 그대로 */
    private static String pretty(String s) {
        String t = s.trim();
        if (!(t.startsWith("{") || t.startsWith("["))) return s;
        try {
            return Json.validate(t) == null ? Json.pretty(t) : s;
        } catch (RuntimeException e) {
            return s;
        }
    }

    private static void setText(JTextArea a, String s) {
        a.setText(s);
        a.setCaretPosition(0);
    }

    private void append(String msg) {
        appendRaw(LocalDateTime.now().format(Ui.SECOND) + "  " + msg);
    }

    private void appendRaw(String line) {
        log.append(line + "\n");
        if (log.getLineCount() > 3000) {
            try { log.replaceRange("", 0, log.getLineEndOffset(500)); } catch (Exception ignored) { }
        }
        log.setCaretPosition(log.getDocument().getLength());
    }
}

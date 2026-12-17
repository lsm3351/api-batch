package com.batchrunner;

import com.batchrunner.core.BatchRunner;
import com.batchrunner.core.MissedRunPlanner;
import com.batchrunner.core.RunItem;
import com.batchrunner.core.Scheduler;
import com.batchrunner.core.CronExpression;
import com.batchrunner.model.AppConfig;
import com.batchrunner.model.BatchJob;
import com.batchrunner.store.ConfigStore;
import com.batchrunner.ui.AppContext;
import com.batchrunner.ui.MainFrame;
import com.batchrunner.ui.Ui;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.io.PrintStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 진입점. 인자가 없으면 GUI, 있으면 콘솔(CLI) 모드.
 * <pre>
 *   --list                                    등록된 작업 목록
 *   --run ID [ID ...]                         지정 작업을 순서대로 즉시 실행
 *   --run-all                                 사용 체크된 작업 전체를 순서대로 실행
 *   --run-group 그룹 [그룹 ...]               지정 그룹의 사용 작업을 목록 순서대로 실행
 *   --recover "시작" "종료" [--mode auto|all|last] [--group 그룹] [--dry-run]
 *                                             누락 회차 계산 후 예정 시각 순으로 실행
 *   --scheduler                               화면 없이 스케줄러만 실행 (Ctrl+C 로 종료)
 *   --config 파일경로                          설정 파일 지정
 * </pre>
 */
public final class Main {

    private Main() { }

    public static void main(String[] args) throws Exception {
        Path configPath = null;
        List<String> rest = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--config") && i + 1 < args.length) configPath = Paths.get(args[++i]);
            else rest.add(args[i]);
        }
        ConfigStore store = new ConfigStore(configPath);
        AppConfig config;
        try {
            config = store.load();
        } catch (Exception e) {
            if (rest.isEmpty()) {
                SwingUtilities.invokeAndWait(() -> Ui.error(null, "설정 파일을 읽을 수 없습니다.\n" + store.getConfigFile() + "\n\n" + e.getMessage()));
            } else {
                System.err.println("설정 파일을 읽을 수 없습니다: " + store.getConfigFile() + " - " + e.getMessage());
            }
            System.exit(2);
            return;
        }
        if (rest.isEmpty()) {
            startGui(store, config);
        } else {
            System.exit(cli(store, config, rest));
        }
    }

    private static void startGui(ConfigStore store, AppConfig config) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {
                // 기본 L&F 사용
            }
            // 최소 런타임(jlink)에서는 Swing 기본 버튼이 영문(Yes/No)으로 나올 수 있어 한글로 고정
            UIManager.put("OptionPane.yesButtonText", "예");
            UIManager.put("OptionPane.noButtonText", "아니오");
            UIManager.put("OptionPane.okButtonText", "확인");
            UIManager.put("OptionPane.cancelButtonText", "취소");
            UIManager.put("FileChooser.openButtonText", "열기");
            UIManager.put("FileChooser.cancelButtonText", "취소");
            AppContext ctx = new AppContext(store, config);
            if (config.getJobs().isEmpty() && config.getVariables().isEmpty()) {
                config.getVariables().add(new com.batchrunner.model.KeyValue("baseUrl", "http://localhost:8080"));
            }
            MainFrame f = new MainFrame(ctx);
            f.setVisible(true);
            if (config.getSettings().schedulerAutoStart && ctx.scheduler.scheduledCount() > 0) ctx.scheduler.start();
        });
    }

    // ------------------------------------------------------------------ CLI

    private static int cli(ConfigStore store, AppConfig config, List<String> args) throws Exception {
        PrintStream out = System.out;
        String cmd = args.get(0);
        CronExpression.DowMode dow = "SPRING".equalsIgnoreCase(config.getSettings().dowMode)
                ? CronExpression.DowMode.SPRING : CronExpression.DowMode.QUARTZ;
        BatchRunner runner = new BatchRunner(config, new com.batchrunner.core.HistoryLog(store.getLogDir()));
        BatchRunner.Listener printer = new BatchRunner.Listener() {
            @Override public void onItemStart(RunItem i) {
                out.println(LocalDateTime.now().format(Ui.SECOND) + "  START  " + i.job.getId() + "  (기준 " + i.baseTime.format(Ui.SECOND) + ")");
            }
            @Override public void onItemFinish(RunItem i) {
                // 예) SUCCESS  MOB0002  31ms  HTTP 200 · 성공 판정: status=COMPLETED
                String r = i.result == null ? "" : "  " + i.result.elapsedMs + "ms  " + i.result.judgement;
                out.println(LocalDateTime.now().format(Ui.SECOND) + "  " + pad(i.status.name()) + i.job.getId() + r);
            }
            @Override public void onLog(String m) { out.println(LocalDateTime.now().format(Ui.SECOND) + "  " + m); }
        };

        switch (cmd) {
            case "--help":
            case "-h":
                out.println(usage());
                return 0;
            case "--list":
                out.println("설정 파일: " + store.getConfigFile());
                for (BatchJob j : config.getJobs()) {
                    out.printf("%s %s %-16s %-40s %-6s %-20s %s%n", j.isEnabled() ? "[사용]" : "[    ]", j.isScheduleEnabled() ? "[스케줄]" : "[      ]",
                            j.getGroup().isEmpty() ? "-" : j.getGroup(), j.getId(), j.getMethod(), j.getCron(), j.getUrl());
                    if (!j.getReservations().isEmpty()) out.println("        한 번 실행 예약: " + String.join(", ", j.getReservations()));
                }
                return 0;
            case "--run":
            case "--run-all":
            case "--run-group": {
                List<RunItem> items = new ArrayList<>();
                LocalDateTime now = LocalDateTime.now().withNano(0);
                if (cmd.equals("--run-all")) {
                    for (BatchJob j : config.getJobs()) if (j.isEnabled()) items.add(new RunItem(j, now, RunItem.SOURCE_MANUAL));
                } else if (cmd.equals("--run-group")) {
                    // 그룹 여러 개를 주면 주어진 그룹 순서대로, 그룹 안에서는 목록 순서대로
                    for (String g : args.subList(1, args.size())) {
                        List<BatchJob> in = config.jobsInGroup(g);
                        if (in.isEmpty()) { System.err.println("그룹을 찾을 수 없습니다: " + g + "  (있는 그룹: " + config.groupNames() + ")"); return 2; }
                        for (BatchJob j : in) if (j.isEnabled()) items.add(new RunItem(j, now, RunItem.SOURCE_MANUAL));
                    }
                } else {
                    for (String id : args.subList(1, args.size())) {
                        BatchJob j = config.findJob(id);
                        if (j == null) { System.err.println("작업을 찾을 수 없습니다: " + id); return 2; }
                        items.add(new RunItem(j, now, RunItem.SOURCE_MANUAL));
                    }
                }
                if (items.isEmpty()) { System.err.println("실행할 작업이 없습니다."); return 2; }
                return finish(out, runner.runBlocking(items, printer), store, config);
            }
            case "--recover": {
                if (args.size() < 3) { System.err.println(usage()); return 2; }
                LocalDateTime from = Ui.parseDateTime(args.get(1));
                LocalDateTime to = Ui.parseDateTime(args.get(2));
                MissedRunPlanner.Mode mode = MissedRunPlanner.Mode.AUTO;
                boolean dry = false;
                List<BatchJob> targets = config.getJobs();
                for (int i = 3; i < args.size(); i++) {
                    if (args.get(i).equals("--dry-run")) dry = true;
                    else if (args.get(i).equals("--group") && i + 1 < args.size()) {
                        String g = args.get(++i);
                        targets = config.jobsInGroup(g);
                        if (targets.isEmpty()) { System.err.println("그룹을 찾을 수 없습니다: " + g + "  (있는 그룹: " + config.groupNames() + ")"); return 2; }
                    }
                    else if (args.get(i).equals("--mode") && i + 1 < args.size()) {
                        String m = args.get(++i).toLowerCase();
                        mode = m.equals("all") ? MissedRunPlanner.Mode.ALL : m.equals("last") ? MissedRunPlanner.Mode.LAST_ONLY : MissedRunPlanner.Mode.AUTO;
                    }
                }
                MissedRunPlanner.Plan plan = MissedRunPlanner.plan(targets, from, to, mode, true,
                        config.getSettings().maxRunsPerJob, dow);
                for (String w : plan.warnings) out.println("경고: " + w);
                out.println("누락 회차 " + plan.items.size() + "건 (" + mode.name() + ")");
                for (RunItem i : plan.items) out.println("  " + i.baseTime.format(Ui.SECOND) + "  " + i.job.getId());
                if (dry || plan.items.isEmpty()) return 0;
                return finish(out, runner.runBlocking(plan.items, printer), store, config);
            }
            case "--scheduler": {
                Scheduler s = new Scheduler(config, runner, () -> dow);
                runner.addListener(printer);
                s.onLog(out::println);
                s.onReservationsChanged(() -> { try { store.save(config); } catch (Exception ignored) { } });
                if (s.scheduledCount() == 0) { System.err.println("스케줄 대상 작업이 없습니다. (사용 + 스케줄 체크, 또는 앞으로의 한 번 실행 예약)"); return 2; }
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    s.stop();
                    try { store.save(config); } catch (Exception ignored) { }
                }));
                s.start();
                out.println("스케줄러 실행 중... (Ctrl+C 로 종료)");
                Thread.currentThread().join();
                return 0;
            }
            default:
                System.err.println("알 수 없는 옵션: " + cmd + "\n\n" + usage());
                return 2;
        }
    }

    private static int finish(PrintStream out, int[] r, ConfigStore store, AppConfig config) {
        out.println("완료: 성공 " + r[0] + " / 실패 " + r[1] + " / 건너뜀 " + r[2] + "   (로그: " + store.getLogDir() + ")");
        try { store.save(config); } catch (Exception ignored) { }
        return r[1] > 0 ? 1 : 0;
    }

    private static String pad(String s) {
        StringBuilder b = new StringBuilder(s);
        while (b.length() < 9) b.append(' ');
        return b.toString();
    }

    private static String usage() {
        return "사용법: BatchRunnerCli [--config 설정파일] <명령>\n"
                + "  (인자 없이 BatchRunner.exe 실행 시 화면 모드)\n\n"
                + "  --list                                    등록된 작업 목록\n"
                + "  --run ID [ID ...]                         지정 작업을 순서대로 즉시 실행\n"
                + "  --run-all                                 사용 체크된 작업 전체를 순서대로 실행\n"
                + "  --run-group 그룹 [그룹 ...]               지정 그룹의 사용 작업을 목록 순서대로 실행\n"
                + "  --recover \"yyyy-MM-dd HH:mm\" \"yyyy-MM-dd HH:mm\" [--mode auto|all|last] [--group 그룹] [--dry-run]\n"
                + "                                            중단 구간의 누락 회차를 예정 시각 순으로 실행\n"
                + "  --scheduler                               화면 없이 스케줄러 실행 (Ctrl+C 종료)\n\n"
                + "종료 코드: 0 = 모두 성공, 1 = 실패 있음, 2 = 인자/설정 오류";
    }
}

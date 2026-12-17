import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Build launcher that needs no script files (.cmd / .sh).
 *
 * <p>Why: the company file transfer system blocks .cmd, shell scripts and .dll files,
 * and also blocks scripts renamed to .txt. This single Java source file replaces
 * build.cmd / package-exe.cmd. JDK 11+ can run a source file directly (no compile step).
 *
 * <pre>
 *   java Build.java            offline build + tests            -> target\batch-runner.jar
 *   java Build.java exe        build + exe with bundled runtime -> dist\BatchRunner\BatchRunner.exe (JDK 14+)
 *   java Build.java online     build while filling repo\ from the internet (only after changing plugin versions)
 * </pre>
 *
 * <p>Run it from the project root (the folder that holds this file). The JDK that runs
 * this file is the JDK used for the build.
 *
 * <p>How it works: exactly what tools\maven\bin\mvn.cmd does. It starts another java process
 * with Maven's boot jar (plexus-classworlds) on the classpath, and points the local
 * repository at the repo\ folder inside the project, so no internet and no ~/.m2 are needed.
 *
 * <p>Note: this file is kept ASCII-only on purpose. JDK 11-17 read source files in the
 * OS default encoding (MS949 on Korean Windows), so non-ASCII text could break compilation.
 */
public class Build {

    public static void main(String[] args) throws Exception {
        Path root = Paths.get("").toAbsolutePath();
        if (!Files.exists(root.resolve("pom.xml"))) {
            fail("pom.xml not found. Run this from the project root folder: " + root);
        }
        String mode = args.length > 0 ? args[0].toLowerCase() : "jar";
        boolean online = mode.equals("online");

        Path javaHome = Paths.get(System.getProperty("java.home"));
        log("JDK = " + javaHome + " (Java " + Runtime.version().feature() + ")");

        // 1) Maven build: clean package (tests included)
        runMaven(root, javaHome, online);
        Path jar = root.resolve("target").resolve("batch-runner.jar");
        if (!Files.exists(jar)) fail("jar was not created: " + jar);
        log("OK : " + jar);

        // 2) optional: exe folder
        if (mode.equals("exe")) {
            packageExe(root, javaHome, jar);
        } else {
            log("To make the exe as well:  java Build.java exe");
        }
    }

    /** Runs the Maven in tools\maven as a separate java process (same arguments as mvn.cmd). */
    private static void runMaven(Path root, Path javaHome, boolean online) throws Exception {
        Path mavenHome = root.resolve("tools").resolve("maven");
        Path boot = mavenHome.resolve("boot");
        if (!Files.isDirectory(boot)) fail("Maven not found: " + mavenHome);

        Path classworlds;
        try (Stream<Path> s = Files.list(boot)) {
            classworlds = s.filter(p -> p.getFileName().toString().startsWith("plexus-classworlds")
                            && p.getFileName().toString().endsWith(".jar"))
                    .findFirst().orElse(null);
        }
        if (classworlds == null) fail("plexus-classworlds jar not found in " + boot);

        List<String> cmd = new ArrayList<>();
        cmd.add(javaExe(javaHome, "java"));
        // Java 22+ warns when a library loads native code; mvn.cmd passes the same flag.
        if (Runtime.version().feature() >= 22) cmd.add("--enable-native-access=ALL-UNNAMED");
        cmd.add("-classpath");
        cmd.add(classworlds.toString());
        cmd.add("-Dclassworlds.conf=" + mavenHome.resolve("bin").resolve("m2.conf"));
        cmd.add("-Dmaven.home=" + mavenHome);
        cmd.add("-Dlibrary.jansi.path=" + mavenHome.resolve("lib").resolve("jansi-native"));
        cmd.add("-Dmaven.multiModuleProjectDirectory=" + root);
        cmd.add("org.codehaus.plexus.classworlds.launcher.Launcher");
        cmd.add("-B");                                              // batch mode: no colors / progress bars
        if (!online) cmd.add("-o");                                 // offline: use only what is in repo\
        cmd.add("-Dmaven.repo.local=" + root.resolve("repo"));      // same as .mvn\maven.config, absolute path
        cmd.add("clean");
        cmd.add("package");

        log("Maven: " + (online ? "online" : "offline") + " clean package ...");
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(root.toFile()).inheritIO();
        pb.environment().put("JAVA_HOME", javaHome.toString());
        int rc = pb.start().waitFor();
        if (rc != 0) fail("Maven build FAILED (exit " + rc + ")");
    }

    /** jlink makes a minimal runtime, jpackage makes the exe folder (same as package-exe.cmd). */
    private static void packageExe(Path root, Path javaHome, Path jar) throws Exception {
        String jlink = javaExe(javaHome, "jlink");
        String jpackage = javaExe(javaHome, "jpackage");
        if (!new File(jpackage).exists()) fail("jpackage not found. JDK 14 or newer is required for the exe.");

        Path target = root.resolve("target");
        Path runtime = target.resolve("runtime");
        Path input = target.resolve("jpackage-input");
        Path dist = root.resolve("dist");
        deleteTree(dist.resolve("BatchRunner"));
        deleteTree(runtime);
        deleteTree(input);
        Files.createDirectories(input);
        Files.copy(jar, input.resolve("batch-runner.jar"), StandardCopyOption.REPLACE_EXISTING);

        log("jlink: building minimal runtime ...");
        exec(root, jlink,
                "--add-modules", "java.base,java.desktop,java.logging,jdk.charsets,jdk.crypto.ec,jdk.localedata,jdk.zipfs",
                "--include-locales=en,ko", "--strip-debug", "--no-header-files", "--no-man-pages",
                "--compress=zip-6", "--output", runtime.toString());

        log("jpackage: creating app image ...");
        exec(root, jpackage, "--type", "app-image",
                "--name", "BatchRunner", "--app-version", "1.0.0", "--vendor", "BatchRunner",
                "--input", input.toString(), "--main-jar", "batch-runner.jar", "--main-class", "com.batchrunner.Main",
                "--runtime-image", runtime.toString(),
                "--add-launcher", "BatchRunnerCli=" + root.resolve("src").resolve("package").resolve("cli-launcher.properties"),
                "--dest", dist.toString());

        Path readme = root.resolve("README.md");
        if (Files.exists(readme)) {
            Files.copy(readme, dist.resolve("BatchRunner").resolve("README.md"), StandardCopyOption.REPLACE_EXISTING);
        }
        log("OK : " + dist.resolve("BatchRunner").resolve("BatchRunner.exe"));
        log("Copy the whole dist\\BatchRunner folder and run BatchRunner.exe.");
    }

    // ------------------------------------------------------------------ helpers

    /** Path of a JDK tool in java.home\bin (".exe" on Windows). */
    private static String javaExe(Path javaHome, String name) {
        boolean win = System.getProperty("os.name").toLowerCase().contains("win");
        return javaHome.resolve("bin").resolve(win ? name + ".exe" : name).toString();
    }

    /** Runs a command with console output passed through; stops the build if it fails. */
    private static void exec(Path dir, String... cmd) throws IOException, InterruptedException {
        int rc = new ProcessBuilder(cmd).directory(dir.toFile()).inheritIO().start().waitFor();
        if (rc != 0) fail(new File(cmd[0]).getName() + " FAILED (exit " + rc + ")");
    }

    /** Deletes a folder and everything in it (no error if it does not exist). */
    private static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) return;
        try (Stream<Path> s = Files.walk(p)) {
            for (Path x : (Iterable<Path>) s.sorted(Comparator.reverseOrder())::iterator) Files.delete(x);
        }
    }

    private static void log(String msg) {
        System.out.println("[build] " + msg);
    }

    private static void fail(String msg) {
        System.out.println("[build] ERROR: " + msg);
        System.exit(1);
    }
}

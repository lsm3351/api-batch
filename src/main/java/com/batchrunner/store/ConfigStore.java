package com.batchrunner.store;

import com.batchrunner.model.AppConfig;
import com.batchrunner.util.Json;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 설정 파일 저장/로드.
 *
 * <h3>파일 위치 (프로그램 폴더 = home)</h3>
 * <pre>
 *   home/data/batch-config.json            설정 (작업, 변수, 옵션)
 *   home/data/backup/batch-config-날짜.json  하루 1회 자동 백업 (그날 첫 저장 직전 상태)
 *   home/logs/                              실행 이력
 * </pre>
 * home 결정 순서: -Dbatchrunner.home 지정값 → jar 가 있는 폴더(jpackage exe 면 exe 폴더) → 현재 폴더.
 * 설치 없이 폴더째 복사해서 쓰는 포터블 방식을 전제로 한다.
 */
public final class ConfigStore {

    private final Path homeDir;
    private final Path configFile;

    /** @param configFileOverride --config 로 지정한 설정 파일 (null 이면 기본 위치) */
    public ConfigStore(Path configFileOverride) {
        this.homeDir = resolveHome();
        this.configFile = configFileOverride != null ? configFileOverride
                : homeDir.resolve("data").resolve("batch-config.json");
    }

    public Path getHomeDir() { return homeDir; }
    public Path getConfigFile() { return configFile; }
    public Path getLogDir() { return homeDir.resolve("logs"); }

    private static Path resolveHome() {
        String prop = System.getProperty("batchrunner.home");
        if (prop != null && !prop.trim().isEmpty()) return Paths.get(prop.trim()).toAbsolutePath();
        try {
            File src = new File(ConfigStore.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (src.isFile()) {
                Path dir = src.toPath().getParent();
                // jpackage 이미지: <앱>/app/batch-runner.jar → 데이터는 <앱> 아래에 둔다
                if (dir.getFileName() != null && dir.getFileName().toString().equalsIgnoreCase("app")
                        && dir.getParent() != null && Files.isDirectory(dir.getParent().resolve("runtime"))) {
                    return dir.getParent();
                }
                return dir;
            }
        } catch (URISyntaxException | SecurityException | NullPointerException ignored) {
            // fall through
        }
        return Paths.get(System.getProperty("user.dir")).toAbsolutePath();
    }

    /** 설정 로드. 파일이 없거나 비어 있으면 빈 설정 (첫 실행) */
    public AppConfig load() throws IOException {
        if (!Files.exists(configFile)) return AppConfig.fromMap(null);
        String text = new String(Files.readAllBytes(configFile), StandardCharsets.UTF_8);
        if (text.trim().isEmpty()) return AppConfig.fromMap(null);
        return AppConfig.fromMap(Json.obj(Json.parse(text)));
    }

    /**
     * 저장. 임시 파일에 다 쓴 뒤 이름을 바꾸는 방식이라, 저장 도중 프로그램이 죽어도
     * 기존 설정 파일이 반쯤 쓰인 상태로 깨지지 않는다. 하루 1회 백업본을 남긴다.
     * 화면 스레드와 작업자 스레드에서 동시에 호출될 수 있어 synchronized.
     */
    public synchronized void save(AppConfig config) throws IOException {
        Files.createDirectories(configFile.toAbsolutePath().getParent());
        if (Files.exists(configFile)) {
            Path backupDir = configFile.toAbsolutePath().getParent().resolve("backup");
            Files.createDirectories(backupDir);
            String day = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
            Path backup = backupDir.resolve("batch-config-" + day + ".json");
            if (!Files.exists(backup)) Files.copy(configFile, backup);
        }
        Path tmp = configFile.resolveSibling(configFile.getFileName() + ".tmp");
        Files.write(tmp, Json.write(config.toMap()).getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}

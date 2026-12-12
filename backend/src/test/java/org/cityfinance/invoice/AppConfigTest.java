package org.cityfinance.invoice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AppConfigTest {
    @TempDir Path temp;

    @Test void loadsLocalEnvAndLetsProcessEnvironmentOverrideIt() throws Exception {
        Path env = temp.resolve(".env");
        Files.writeString(env, "# local backend configuration\nGEMINI_API_KEY=local-placeholder\nPORT=7070\n");

        AppConfig fromFile = AppConfig.loadFrom(List.of(env), Map.of());
        assertTrue(fromFile.contains("GEMINI_API_KEY"));
        assertEquals("local-placeholder", fromFile.get("GEMINI_API_KEY", ""));
        assertEquals(env.toAbsolutePath().normalize().toString(), fromFile.sourceDescription("GEMINI_API_KEY"));

        AppConfig overridden = AppConfig.loadFrom(List.of(env), Map.of("GEMINI_API_KEY", "process-placeholder"));
        assertEquals("process-placeholder", overridden.get("GEMINI_API_KEY", ""));
        assertEquals("process environment", overridden.sourceDescription("GEMINI_API_KEY"));
    }

    @Test void rootEnvWinsOverStaleBackendEnvFromAnUnrelatedWorkingDirectory() throws Exception {
        Path project = temp.resolve("invoice-project");
        Path backendEnv = project.resolve("backend/.env");
        Path rootEnv = project.resolve(".env");
        Path classes = project.resolve("backend/target/classes");
        Files.createDirectories(classes);
        Files.createDirectories(backendEnv.getParent());
        Files.writeString(backendEnv, "GEMINI_API_KEY=backend-placeholder\n");
        Files.writeString(rootEnv, "GEMINI_API_KEY=root-placeholder\n");

        List<Path> discovered = AppConfig.discoverEnvFiles(temp.resolve("elsewhere"), classes);
        AppConfig config = AppConfig.loadFrom(discovered, Map.of());
        assertEquals("root-placeholder", config.get("GEMINI_API_KEY", ""));
        AppConfig osOverride = AppConfig.loadFrom(discovered, Map.of("GEMINI_API_KEY", "process-placeholder"));
        assertEquals("process-placeholder", osOverride.get("GEMINI_API_KEY", ""));
    }

    @Test void relativeDataPathsAreAnchoredToBackendDirectory() {
        Path backend = temp.resolve("project/backend");
        assertEquals(backend.resolve("data/invoices.db").toAbsolutePath().normalize(), AppConfig.resolveBackendPath(backend, "data/invoices.db"));
        Path absolute = temp.resolve("custom.db").toAbsolutePath();
        assertEquals(absolute.normalize(), AppConfig.resolveBackendPath(backend, absolute.toString()));
    }
}

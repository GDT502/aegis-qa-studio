package automation.analyst;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class CiPackService {

    private static final List<PackDescriptor> DESCRIPTORS = List.of(
            new PackDescriptor("dockerfile", "Dockerfile", "Dockerfile",
                    "Container image with JDK 17, Maven & Headless Firefox ESR"),
            new PackDescriptor("compose", "Docker Compose", "docker-compose.yml",
                    "1-command local Serenity Studio + CI runner stack"),
            new PackDescriptor("github_actions", "GitHub Actions Pipeline", ".github/workflows/qa-pipeline.yml",
                    "PR gate: Checkstyle + Studio Self-Test + Headless Firefox Serenity reports")
    );

    private final Path projectRoot;

    public CiPackService(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    public record CiArtifact(
            String id,
            String title,
            String relativePath,
            String description,
            boolean present,
            int lineCount,
            String content) {
    }

    public record CiPackSnapshot(
            boolean ready,
            int presentCount,
            int totalCount,
            String quickStartCommand,
            List<CiArtifact> artifacts) {
    }

    private record PackDescriptor(String id, String title, String relativePath, String description) {
    }

    public CiPackSnapshot inspect() {
        List<CiArtifact> list = new ArrayList<>();
        int present = 0;
        for (PackDescriptor desc : DESCRIPTORS) {
            Path file = projectRoot.resolve(desc.relativePath());
            boolean exists = Files.isRegularFile(file);
            String content = "";
            int lines = 0;
            if (exists) {
                present++;
                try {
                    content = Files.readString(file, StandardCharsets.UTF_8);
                    lines = content.isBlank() ? 0 : content.split("\\R").length;
                } catch (IOException ignored) {
                    content = "";
                }
            }
            list.add(new CiArtifact(
                    desc.id(),
                    desc.title(),
                    desc.relativePath(),
                    desc.description(),
                    exists,
                    lines,
                    content
            ));
        }
        boolean ready = present == DESCRIPTORS.size();
        return new CiPackSnapshot(
                ready,
                present,
                DESCRIPTORS.size(),
                "docker compose up --build",
                list
        );
    }
}

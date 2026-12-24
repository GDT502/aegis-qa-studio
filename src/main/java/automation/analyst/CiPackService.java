package automation.analyst;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

public final class CiPackService {

    public static final String GITHUB_WORKFLOW_REL_PATH = ".github/workflows/qa-pipeline.yml";

    private static final List<PackDescriptor> DESCRIPTORS = List.of(
            new PackDescriptor("dockerfile", "Dockerfile", "Dockerfile",
                    "Container image with JDK 17, Maven & Headless Firefox ESR"),
            new PackDescriptor("compose", "Docker Compose", "docker-compose.yml",
                    "1-command local Aegis QA Studio + CI runner stack"),
            new PackDescriptor("github_actions", "GitHub Actions CI + PR Gate", GITHUB_WORKFLOW_REL_PATH,
                    "PR gate: Checkstyle + Unit/Self-Test + PR Summary Comment + Slack/Teams Webhook")
    );

    private final Path projectRoot;

    public CiPackService(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    public record WorkflowOptions(
            String defaultBranch,
            String defaultTagFilter,
            boolean postPrComment,
            boolean dispatchWebhookSecret,
            boolean uploadReportsArtifact) {

        public static WorkflowOptions defaults() {
            return new WorkflowOptions("main", "not @pending and not @wip", true, true, true);
        }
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

    public String generateGitHubActionsWorkflow(WorkflowOptions rawOptions) {
        WorkflowOptions opt = rawOptions == null ? WorkflowOptions.defaults() : rawOptions;
        String branch = sanitizeYamlScalar(opt.defaultBranch(), "main");
        String tagFilter = sanitizeYamlScalar(opt.defaultTagFilter(), "not @pending and not @wip");

        StringBuilder yml = new StringBuilder();
        yml.append("name: Aegis QA Studio CI & PR Quality Gate\n\n");
        yml.append("permissions:\n");
        yml.append("  contents: read\n");
        if (opt.postPrComment()) {
            yml.append("  pull-requests: write\n");
        }
        yml.append("\n");
        yml.append("on:\n");
        yml.append("  push:\n");
        yml.append("    branches: [ ").append(branch).append(" ]\n");
        yml.append("  pull_request:\n");
        yml.append("    branches: [ ").append(branch).append(" ]\n");
        yml.append("  workflow_dispatch:\n");
        yml.append("    inputs:\n");
        yml.append("      tag_filter:\n");
        yml.append("        description: \"Optional Cucumber tag filter (e.g. @smoke, @stage:Ready_in_QA)\"\n");
        yml.append("        required: false\n");
        yml.append("        default: \"").append(tagFilter).append("\"\n\n");

        yml.append("jobs:\n");
        yml.append("  unit-and-studio-self-test:\n");
        yml.append("    name: Checkstyle, Unit Tests & Studio Self-Test\n");
        yml.append("    runs-on: ubuntu-latest\n");
        yml.append("    steps:\n");
        yml.append("      - name: Checkout repository\n");
        yml.append("        uses: actions/checkout@v6\n\n");
        yml.append("      - name: Setup JDK 17\n");
        yml.append("        uses: actions/setup-java@v5\n");
        yml.append("        with:\n");
        yml.append("          distribution: temurin\n");
        yml.append("          java-version: \"17\"\n");
        yml.append("          cache: maven\n\n");
        yml.append("      - name: Run Checkstyle, Unit Tests & Studio Self-Test Guard\n");
        yml.append("        run: ./mvnw --batch-mode clean test\n\n");
        yml.append("      - name: Publish Unit Gate Summary\n");
        yml.append("        if: always()\n");
        yml.append("        run: |\n");
        yml.append("          echo \"### 🛡️ Aegis QA Studio — Unit & Self-Test Gate\" >> \"$GITHUB_STEP_SUMMARY\"\n");
        yml.append("          echo \"- Status: **${{ job.status }}**\" >> \"$GITHUB_STEP_SUMMARY\"\n\n");

        yml.append("  bdd-acceptance-and-pr-gate:\n");
        yml.append("    name: Headless Firefox BDD Suite & PR Quality Gate\n");
        yml.append("    needs: unit-and-studio-self-test\n");
        yml.append("    runs-on: ubuntu-latest\n");
        yml.append("    steps:\n");
        yml.append("      - name: Checkout repository\n");
        yml.append("        uses: actions/checkout@v6\n\n");
        yml.append("      - name: Setup JDK 17\n");
        yml.append("        uses: actions/setup-java@v5\n");
        yml.append("        with:\n");
        yml.append("          distribution: temurin\n");
        yml.append("          java-version: \"17\"\n");
        yml.append("          cache: maven\n\n");
        yml.append("      - name: Run Java BDD Acceptance Tests (Headless Firefox)\n");
        yml.append("        env:\n");
        yml.append("          GEMINI_API_KEY: ${{ secrets.GEMINI_API_KEY }}\n");
        yml.append("          TAG_FILTER: ${{ github.event.inputs.tag_filter || '")
                .append(tagFilter.replace("'", "''")).append("' }}\n");
        yml.append("        run: |\n");
        yml.append("          FEATURE_COUNT=$(find src/test/resources/features -name '*.feature' "
                + "2>/dev/null | wc -l)\n");
        yml.append("          if [ \"$FEATURE_COUNT\" -gt 0 ]; then\n");
        yml.append("            echo \"Running $FEATURE_COUNT committed .feature file(s) on Headless Firefox...\"\n");
        yml.append("            ./mvnw --batch-mode verify -Pci -DskipUTs -DfailIfNoTests=false \\\n");
        yml.append("              -Denvironment=firefox \\\n");
        yml.append("              -Dself.healing.strategy=heuristic-first \\\n");
        yml.append("              -Dcucumber.filter.tags=\"$TAG_FILTER\"\n");
        yml.append("          else\n");
        yml.append("            echo \"Clean-slate repo (0 committed .feature files) — \"\n");
        yml.append("            echo \"compiling & skipping browser BDD.\"\n");
        yml.append("            ./mvnw --batch-mode test-compile\n");
        yml.append("          fi\n\n");

        yml.append("      - name: Generate Aegis PR Quality Gate Summary & Dispatch Team Webhook\n");
        yml.append("        if: always()\n");
        if (opt.dispatchWebhookSecret()) {
            yml.append("        env:\n");
            yml.append("          AEGIS_WEBHOOK_URL: ${{ secrets.AEGIS_WEBHOOK_URL }}\n");
        }
        yml.append("        run: |\n");
        yml.append("          ./mvnw --batch-mode -q dependency:build-classpath -Dmdep.outputFile=target/ci-cp.txt\n");
        yml.append("          CP=\"target/classes:$(cat target/ci-cp.txt)\"\n");
        if (opt.dispatchWebhookSecret()) {
            yml.append("          if [ -n \"$AEGIS_WEBHOOK_URL\" ]; then\n");
            yml.append("            java -cp \"$CP\" automation.analyst.TeamNotificationService \\\n");
            yml.append("              --project-root . --write-pr-summary target/aegis-pr-summary.md \\\n");
            yml.append("              --webhook-url \"$AEGIS_WEBHOOK_URL\"\n");
            yml.append("          else\n");
            yml.append("            java -cp \"$CP\" automation.analyst.TeamNotificationService \\\n");
            yml.append("              --project-root . --write-pr-summary target/aegis-pr-summary.md\n");
            yml.append("          fi\n");
        } else {
            yml.append("          java -cp \"$CP\" automation.analyst.TeamNotificationService \\\n");
            yml.append("            --project-root . --write-pr-summary target/aegis-pr-summary.md\n");
        }
        yml.append("          cat target/aegis-pr-summary.md >> \"$GITHUB_STEP_SUMMARY\"\n\n");

        if (opt.postPrComment()) {
            yml.append("      - name: Post or Update GitHub PR Quality Gate Comment\n");
            yml.append("        if: always() && github.event_name == 'pull_request'\n");
            yml.append("        uses: actions/github-script@v7\n");
            yml.append("        with:\n");
            yml.append("          script: |\n");
            yml.append("            const fs = require('fs');\n");
            yml.append("            const body = fs.readFileSync('target/aegis-pr-summary.md', 'utf8');\n");
            yml.append("            const marker = '").append(TeamNotificationService.PR_COMMENT_MARKER).append("';\n");
            yml.append("            const { data: comments } = await github.rest.issues.listComments({\n");
            yml.append("              owner: context.repo.owner,\n");
            yml.append("              repo: context.repo.repo,\n");
            yml.append("              issue_number: context.issue.number\n");
            yml.append("            });\n");
            yml.append("            const existing = comments.find(c => c.body && c.body.includes(marker));\n");
            yml.append("            if (existing) {\n");
            yml.append("              await github.rest.issues.updateComment({\n");
            yml.append("                owner: context.repo.owner,\n");
            yml.append("                repo: context.repo.repo,\n");
            yml.append("                comment_id: existing.id,\n");
            yml.append("                body\n");
            yml.append("              });\n");
            yml.append("            } else {\n");
            yml.append("              await github.rest.issues.createComment({\n");
            yml.append("                owner: context.repo.owner,\n");
            yml.append("                repo: context.repo.repo,\n");
            yml.append("                issue_number: context.issue.number,\n");
            yml.append("                body\n");
            yml.append("              });\n");
            yml.append("            }\n\n");
        }

        if (opt.uploadReportsArtifact()) {
            yml.append("      - name: Upload Aegis Interactive & Summary Reports\n");
            yml.append("        if: always()\n");
            yml.append("        uses: actions/upload-artifact@v6\n");
            yml.append("        with:\n");
            yml.append("          name: aegis-qa-reports\n");
            yml.append("          if-no-files-found: warn\n");
            yml.append("          path: |\n");
            yml.append("            target/site/aegis-reports/\n");
            yml.append("            target/universal-reports/\n");
            yml.append("            target/failsafe-reports/\n");
            yml.append("            target/healing-report.json\n");
            yml.append("            target/aegis-pr-summary.md\n");
            yml.append("          retention-days: 14\n");
        }
        return yml.toString();
    }

    public CiPackSnapshot writeGitHubActionsWorkflow(WorkflowOptions options) throws IOException {
        Path target = projectRoot.resolve(GITHUB_WORKFLOW_REL_PATH).normalize();
        if (!target.startsWith(projectRoot)) {
            throw new IllegalArgumentException("Workflow path escapes workspace root.");
        }
        Files.createDirectories(target.getParent());
        String yaml = generateGitHubActionsWorkflow(options);
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, yaml, StandardCharsets.UTF_8);
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        return inspect();
    }

    private static String sanitizeYamlScalar(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String clean = value.replace("\r", "").replace("\n", "").replace("\"", "").trim();
        return clean.isBlank() ? fallback : clean;
    }
}

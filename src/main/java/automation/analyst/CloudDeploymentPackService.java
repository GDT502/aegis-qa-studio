package automation.analyst;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class CloudDeploymentPackService {

    private final Path projectRoot;

    public CloudDeploymentPackService(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    public record CloudBlueprint(
            String id,
            String category,
            String title,
            String targetPath,
            String description,
            boolean savedInRepo,
            String content) {
    }

    public record BlueprintPackSnapshot(
            int totalBlueprints,
            int savedCount,
            List<CloudBlueprint> blueprints) {
    }

    public BlueprintPackSnapshot listBlueprints() {
        List<CloudBlueprint> raw = buildAllBlueprints();
        List<CloudBlueprint> evaluated = new ArrayList<>();
        int saved = 0;
        for (CloudBlueprint bp : raw) {
            boolean exists = Files.isRegularFile(projectRoot.resolve(bp.targetPath()));
            if (exists) {
                saved++;
            }
            evaluated.add(new CloudBlueprint(
                    bp.id(), bp.category(), bp.title(), bp.targetPath(),
                    bp.description(), exists, bp.content()));
        }
        return new BlueprintPackSnapshot(evaluated.size(), saved, evaluated);
    }

    public CloudBlueprint saveBlueprint(String blueprintId) throws IOException {
        CloudBlueprint target = buildAllBlueprints().stream()
                .filter(b -> b.id().equals(blueprintId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown blueprint ID: " + blueprintId));
        Path out = projectRoot.resolve(target.targetPath()).normalize();
        if (!out.startsWith(projectRoot)) {
            throw new IllegalArgumentException("Invalid target path.");
        }
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        Files.writeString(out, target.content(), StandardCharsets.UTF_8);
        return new CloudBlueprint(
                target.id(), target.category(), target.title(), target.targetPath(),
                target.description(), true, target.content());
    }

    private static List<CloudBlueprint> buildAllBlueprints() {
        return List.of(
                new CloudBlueprint(
                        "gitlab-ci", "CI/CD Pipeline", "GitLab CI", ".gitlab-ci.yml",
                        "Runs Checkstyle, Aegis Self-Test & headless Firefox acceptance suite on GitLab Runners",
                        false,
                        """
                        image: maven:3.9.9-eclipse-temurin-17

                        stages:
                          - self-test
                          - acceptance

                        aegis_unit_and_self_test:
                          stage: self-test
                          script:
                            - mvn --batch-mode clean test

                        headless_bdd_suite:
                          stage: acceptance
                          before_script:
                            - apt-get update && apt-get install -y firefox-esr
                          script:
                            - mvn --batch-mode verify -Denvironment=firefox -Dcucumber.filter.tags="not @pending"
                          artifacts:
                            when: always
                            paths:
                              - target/site/aegis-reports/
                              - target/failsafe-reports/
                            reports:
                              junit: target/surefire-reports/TEST-*.xml
                        """),
                new CloudBlueprint(
                        "azure-pipelines", "CI/CD Pipeline", "Azure DevOps Pipelines", "azure-pipelines.yml",
                        "Azure Pipelines YAML publishing JUnit XML & HTML test reports",
                        false,
                        """
                        trigger:
                          - main

                        pool:
                          vmImage: ubuntu-latest

                        steps:
                          - task: JavaToolInstaller@0
                            inputs:
                              versionSpec: '17'
                              jdkArchitectureOption: 'x64'
                              jdkSourceOption: 'PreInstalled'
                          - script: mvn --batch-mode clean test
                            displayName: 'Checkstyle, Unit Tests & Aegis Self-Test'
                          - script: mvn --batch-mode verify -Denvironment=firefox -Dcucumber.filter.tags="not @pending"
                            displayName: 'Headless Firefox Acceptance Suite'
                          - task: PublishTestResults@2
                            condition: always()
                            inputs:
                              testResultsFormat: 'JUnit'
                              testResultsFiles: '**/TEST-*.xml'
                        """),
                new CloudBlueprint(
                        "jenkinsfile", "CI/CD Pipeline", "Jenkins Pipeline", "Jenkinsfile",
                        "Declarative Jenkinsfile using the repo Dockerfile for consistent CI runs",
                        false,
                        """
                        pipeline {
                          agent { dockerfile true }
                          stages {
                            stage('Aegis Self-Test & Unit Gate') {
                              steps {
                                sh 'mvn --batch-mode clean test'
                              }
                            }
                            stage('Headless Firefox Acceptance') {
                              steps {
                                sh 'mvn --batch-mode verify -Denvironment=firefox -Dcucumber.filter.tags="not @pending"'
                              }
                            }
                          }
                          post {
                            always {
                              junit 'target/surefire-reports/TEST-*.xml'
                            }
                          }
                        }
                        """),
                new CloudBlueprint(
                        "aws-ecs", "Cloud Hosting", "AWS ECS / Fargate", "deploy/aws-ecs-task.json",
                        "Deploy Aegis QA Studio container on AWS ECS Fargate with /api/self-test/run health check",
                        false,
                        """
                        {
                          "family": "aegis-qa-studio",
                          "networkMode": "awsvpc",
                          "requiresCompatibilities": ["FARGATE"],
                          "cpu": "1024",
                          "memory": "2048",
                          "containerDefinitions": [
                            {
                              "name": "aegis-studio",
                              "image": "<ACCOUNT_ID>.dkr.ecr.<REGION>.amazonaws.com/aegis-qa-studio:latest",
                              "portMappings": [{ "containerPort": 8080, "protocol": "tcp" }],
                              "environment": [{ "name": "ANALYST_PORT", "value": "8080" }],
                              "healthCheck": {
                                "command": ["CMD-SHELL", "curl -fsS http://127.0.0.1:8080/api/self-test/run || exit 1"],
                                "interval": 30,
                                "timeout": 5,
                                "retries": 3
                              }
                            }
                          ]
                        }
                        """),
                new CloudBlueprint(
                        "gcp-cloudrun", "Cloud Hosting", "Google Cloud Run", "deploy/gcp-cloudrun.yaml",
                        "Serverless container deployment on Google Cloud Run (scales to zero when idle)",
                        false,
                        """
                        apiVersion: serving.knative.dev/v1
                        kind: Service
                        metadata:
                          name: aegis-qa-studio
                        spec:
                          template:
                            spec:
                              containers:
                                - image: gcr.io/<PROJECT_ID>/aegis-qa-studio:latest
                                  ports:
                                    - containerPort: 8080
                                  env:
                                    - name: ANALYST_PORT
                                      value: "8080"
                                  resources:
                                    limits:
                                      cpu: "2"
                                      memory: 2Gi
                        """),
                new CloudBlueprint(
                        "azure-containerapp", "Cloud Hosting", "Azure Container Apps",
                        "deploy/azure-containerapp.yaml",
                        "Managed container deployment on Microsoft Azure Container Apps",
                        false,
                        """
                        properties:
                          configuration:
                            ingress:
                              external: true
                              targetPort: 8080
                          template:
                            containers:
                              - name: aegis-qa-studio
                                image: <ACR_NAME>.azurecr.io/aegis-qa-studio:latest
                                resources:
                                  cpu: 1.0
                                  memory: 2Gi
                                env:
                                  - name: ANALYST_PORT
                                    value: "8080"
                        """)
        );
    }
}

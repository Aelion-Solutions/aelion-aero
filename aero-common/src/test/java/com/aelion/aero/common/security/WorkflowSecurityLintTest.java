package com.aelion.aero.common.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Static security lint over {@code .github/workflows/*.yml} enforcing expression-injection
 * hygiene, SemVer tag validation, least-privilege job permissions, and {@code persist-credentials: false}.
 */
class WorkflowSecurityLintTest {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    @Test
    @SuppressWarnings("unchecked")
    void workflowsContainZeroExpressionInterpolationsInRunScriptsAndHardenRelease() throws Exception {
        Path workflowsDir = findWorkflowsDir();
        assertNotNull(workflowsDir, "Could not locate .github/workflows directory from test working dir");

        try (Stream<Path> files = Files.list(workflowsDir)) {
            List<Path> ymlFiles = files
                    .filter(p -> p.getFileName().toString().endsWith(".yml")
                            || p.getFileName().toString().endsWith(".yaml"))
                    .collect(java.util.stream.Collectors.<Path>toList());
            assertFalse(ymlFiles.isEmpty(), "Expected workflow files in .github/workflows");

            for (Path workflow : ymlFiles) {
                Map<String, Object> doc = YAML.readValue(
                        Files.readAllBytes(workflow),
                        Map.class);
                Map<String, Object> jobs = (Map<String, Object>) doc.get("jobs");
                assertNotNull(jobs, "Workflow missing jobs: " + workflow.getFileName());

                for (Map.Entry<String, Object> jobEntry : jobs.entrySet()) {
                    Map<String, Object> job = (Map<String, Object>) jobEntry.getValue();
                    List<Map<String, Object>> steps = (List<Map<String, Object>>) job.get("steps");
                    if (steps == null) {
                        continue;
                    }
                    for (Map<String, Object> step : steps) {
                        Object runObj = step.get("run");
                        if (runObj instanceof String) {
                            String runScript = (String) runObj;
                            assertFalse(runScript.contains("${{"),
                                    "Expression interpolation '${{' inside run: script in "
                                            + workflow.getFileName() + " job '" + jobEntry.getKey()
                                            + "' step '" + step.get("name") + "'");
                        }
                        Object usesObj = step.get("uses");
                        if (usesObj instanceof String && ((String) usesObj).startsWith("actions/checkout@")) {
                            Map<String, Object> withMap = (Map<String, Object>) step.get("with");
                            assertNotNull(withMap, "actions/checkout must set persist-credentials: false in "
                                    + workflow.getFileName());
                            assertTrue(Boolean.FALSE.equals(withMap.get("persist-credentials")),
                                    "actions/checkout must set persist-credentials: false in "
                                            + workflow.getFileName() + " job '" + jobEntry.getKey() + "'");
                        }
                    }
                }
            }
        }

        // Verify release.yml enforces SemVer validation, empty top-level permissions, and read-only build job
        Path releaseFile = workflowsDir.resolve("release.yml");
        String releaseRaw = new String(Files.readAllBytes(releaseFile), StandardCharsets.UTF_8);
        assertTrue(releaseRaw.contains("^v[0-9]+\\.[0-9]+\\.[0-9]+(-[0-9A-Za-z.-]+)?$"),
                "release.yml must validate tags against strict SemVer regex");
        assertTrue(releaseRaw.contains("head_repository.full_name == github.repository"),
                "release.yml must restrict workflow_run to same-repository push events");

        Map<String, Object> releaseDoc = YAML.readValue(releaseRaw, Map.class);
        Object topPerms = releaseDoc.get("permissions");
        assertTrue(topPerms instanceof Map && ((Map<?, ?>) topPerms).isEmpty(),
                "release.yml must set empty top-level permissions: {} and scope minimally per job");

        Map<String, Object> releaseJobs = (Map<String, Object>) releaseDoc.get("jobs");
        Map<String, Object> buildJob = (Map<String, Object>) releaseJobs.get("build");
        assertNotNull(buildJob, "release.yml must separate build job from publish job");
        Map<String, Object> buildPerms = (Map<String, Object>) buildJob.get("permissions");
        assertNotNull(buildPerms, "release.yml build job must declare explicit minimal permissions");
        assertTrue("read".equals(buildPerms.get("contents")) && buildPerms.size() == 1,
                "release.yml build job must only hold contents: read");
    }

    private static Path findWorkflowsDir() {
        Path cur = Paths.get("").toAbsolutePath();
        for (int i = 0; i < 6 && cur != null; i++) {
            Path candidate = cur.resolve(".github/workflows");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            cur = cur.getParent();
        }
        return null;
    }
}

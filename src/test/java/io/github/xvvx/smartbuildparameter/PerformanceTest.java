package io.github.xvvx.smartbuildparameter;

import hudson.model.FreeStyleProject;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.StringParameterDefinition;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.htmlunit.WebRequest;
import org.htmlunit.WebResponse;
import org.htmlunit.html.HtmlPage;
import org.htmlunit.util.WebConnectionWrapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Performance cases of docs/TEST_PLAN.md §6 (NFR-1).
 *
 * <ul>
 *   <li>TC-PERF-001: Build With Parameters render latency with 50 static options plus a
 *       cache-hit dynamic source — P95 &lt; 2 s.</li>
 *   <li>TC-PERF-002: the default source timeouts (shell 5 s / HTTP 10 s) are enforced.</li>
 *   <li>TC-PERF-003: ten concurrent form opens cause no command storm (TTL cache single-flight).</li>
 * </ul>
 */
@WithJenkins
class PerformanceTest {

    /** NFR-1 budget for the build-page render (P95). */
    private static final long P95_BUDGET_MS = 2_000;
    private static final int WARMUP_RENDERS = 5;
    private static final int MEASURED_RENDERS = 40;

    @TempDir
    File tmp;

    /** TC-PERF-001 fixture: 50 static checkbox options, a cached and an uncached dynamic source, one native parameter. */
    private static FreeStyleProject perfJob(JenkinsRule r, File marker) throws Exception {
        StringBuilder options = new StringBuilder();
        for (int i = 1; i <= 50; i++) {
            options.append(String.format("option-%02d", i)).append('\n');
        }
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(
                new SmartCheckboxParameterDefinition("REGIONS", options.toString(), "option-01", ",", 0, "static"),
                new SmartSelectParameterDefinition("BRANCH", "single", null, "", null,
                        new ShellSelectSource("echo x >> " + marker.getPath() + "; printf 'main\\ndev'", null, 60, null),
                        "cache-hit source"),
                new SmartSelectParameterDefinition("SVCS", "multiple", null, "", null,
                        new ShellSelectSource("printf 'api\\nweb\\nworker'", null, null, null), "uncached source"),
                new StringParameterDefinition("STR", "value", "native")));
        return p;
    }

    /** TC-PERF-001: P95 of the build-page render (HtmlUnit load, JavaScript off ⇒ server render + parse). */
    @Test
    void buildPageRenderLatency(JenkinsRule r) throws Exception {
        File marker = new File(tmp, "p95");
        FreeStyleProject p = perfJob(r, marker);
        String url = "job/" + p.getName() + "/build";
        AtomicLong documentNs = new AtomicLong();

        try (JenkinsRule.WebClient wc = r.createWebClient()) {
            wc.setThrowExceptionOnFailingStatusCode(false); // the build form answers 405 on purpose
            // Second, tighter metric: the HTTP round trip of the form document itself.
            wc.setWebConnection(new WebConnectionWrapper(wc) {
                @Override
                public WebResponse getResponse(WebRequest request) throws java.io.IOException {
                    long start = System.nanoTime();
                    WebResponse response = super.getResponse(request);
                    if (request.getUrl().getPath().endsWith("/build")) {
                        documentNs.set(System.nanoTime() - start);
                    }
                    return response;
                }
            });

            for (int i = 0; i < WARMUP_RENDERS; i++) {
                wc.goTo(url);
            }
            long[] totalMs = new long[MEASURED_RENDERS];
            long[] documentMs = new long[MEASURED_RENDERS];
            for (int i = 0; i < MEASURED_RENDERS; i++) {
                long start = System.nanoTime();
                wc.goTo(url);
                totalMs[i] = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                documentMs[i] = TimeUnit.NANOSECONDS.toMillis(documentNs.get());
            }
            Arrays.sort(totalMs);
            Arrays.sort(documentMs);
            long p50 = totalMs[MEASURED_RENDERS / 2];
            long p95 = totalMs[(int) Math.ceil(MEASURED_RENDERS * 0.95) - 1];
            long max = totalMs[MEASURED_RENDERS - 1];
            System.out.printf("TC-PERF-001 build page render, n=%d (after %d warm-ups): page load p50=%dms p95=%dms max=%dms; "
                            + "form document round trip p50=%dms p95=%dms max=%dms%n",
                    MEASURED_RENDERS, WARMUP_RENDERS, p50, p95, max,
                    documentMs[MEASURED_RENDERS / 2], documentMs[(int) Math.ceil(MEASURED_RENDERS * 0.95) - 1],
                    documentMs[MEASURED_RENDERS - 1]);

            assertTrue(p95 < P95_BUDGET_MS, String.format("render P95 %dms exceeds the %dms budget (NFR-1)", p95, P95_BUDGET_MS));
            assertEquals(1, Files.readAllLines(marker.toPath()).size(),
                    "TTL cache: every warm-up and measured render shared ONE command execution");
        }
    }

    /** TC-PERF-003: ten concurrent form opens on a cold cache execute the source exactly once, with no thread errors. */
    @Test
    void concurrentFormOpensExecuteSourceOnce(JenkinsRule r) throws Exception {
        File marker = new File(tmp, "concurrent");
        FreeStyleProject p = perfJob(r, marker); // TTL 60 s, cache cold
        String url = "job/" + p.getName() + "/build";
        int threads = 10;

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        // One client per thread (HtmlUnit clients are not thread-safe); created up front because
        // JenkinsRule keeps its client registry in a plain list.
        List<JenkinsRule.WebClient> clients = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            JenkinsRule.WebClient wc = r.createWebClient();
            wc.setThrowExceptionOnFailingStatusCode(false);
            clients.add(wc);
        }
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (JenkinsRule.WebClient wc : clients) {
                futures.add(pool.submit((Callable<Boolean>) () -> {
                    start.await();
                    HtmlPage page = wc.goTo(url);
                    return page.getFirstByXPath("//input[@type='radio' and @value='main']") != null;
                }));
            }
            start.countDown();
            for (Future<Boolean> f : futures) {
                assertTrue(f.get(), "every concurrent render got the cached-source options");
            }
        } finally {
            for (JenkinsRule.WebClient wc : clients) {
                wc.close();
            }
            pool.shutdownNow();
        }
        assertEquals(1, Files.readAllLines(marker.toPath()).size(),
                "no command storm: exactly one execution under 10 concurrent renders");
    }

    /** TC-PERF-002: the documented default timeouts are what the sources actually apply. */
    @Test
    void defaultTimeoutsAreEnforced() throws Exception {
        assertEquals(5, new ShellSelectSource("true", null, null, null).getTimeoutSeconds(), "shell default");
        try (StubServer stub = new StubServer()) {
            stub.on("/slow", exchange -> {
                try {
                    Thread.sleep(20_000);
                    StubServer.respond(exchange, 200, "[\"late\"]".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (java.io.IOException ignored) {
                    // the client has already given up — expected
                }
            });
            HttpSelectSource slow = new HttpSelectSource(stub.base() + "/slow", null, null, null, null, null, null, null);
            assertEquals(10, slow.getTimeoutSeconds(), "HTTP default");

            long start = System.nanoTime();
            SmartSelectParameterDefinition.OptionsResult shell = new SmartSelectParameterDefinition(
                    "S", "single", null, "", null, new ShellSelectSource("sleep 30", null, null, null), "").getOptionsOrError();
            long shellMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertNotNull(shell.error, "default shell timeout fired");
            assertTrue(shell.error.contains("5"), "message names the 5s default: " + shell.error);

            start = System.nanoTime();
            SmartSelectParameterDefinition.OptionsResult http = new SmartSelectParameterDefinition(
                    "H", "single", null, "", null, slow, "").getOptionsOrError();
            long httpMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertNotNull(http.error, "default HTTP timeout fired");
            assertTrue(http.error.contains("10"), "message names the 10s default: " + http.error);

            assertTrue(shellMs >= 4_000 && shellMs < 15_000, "shell default timeout ≈ 5s, took " + shellMs + "ms");
            assertTrue(httpMs >= 9_000 && httpMs < 20_000, "HTTP default timeout ≈ 10s, took " + httpMs + "ms");
            System.out.printf("TC-PERF-002 default timeouts: shell aborted after %dms (default 5s), HTTP after %dms (default 10s)%n",
                    shellMs, httpMs);
        }
    }
}

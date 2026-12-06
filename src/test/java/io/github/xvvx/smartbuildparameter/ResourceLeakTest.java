package io.github.xvvx.smartbuildparameter;

import hudson.model.FreeStyleProject;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.StringParameterDefinition;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Resource cases of docs/TEST_PLAN.md §4.9 / §6 (TC-RES-001 … 012): every execution of a source
 * releases what it acquired — processes, threads, pipe descriptors, connections — and repeated
 * rendering retains no heap. Each case fails on the code before the fixes it guards:
 *
 * <ul>
 *   <li>shell: {@code destroyForcibly()} killed the shell only, so a timed-out command left its
 *       children running (holding the pipes, and with them two blocked drain threads and two
 *       descriptors per fetch); a child left in the background on purpose cost 5 s + 5 s of
 *       joining per fetch and the same leak; stdin was never closed.</li>
 *   <li>cleanup: the first fix looked leftovers up too early for a child that was forked right
 *       before the command returned — its environment is published only at the end of
 *       {@code execve}, so it was not recognised, kept the pipes, and with {@code join(0)} on
 *       blocked drain threads one build page took 603 s, the lifetime of that child
 *       (TC-RES-009 … 012).</li>
 *   <li>HTTP: the JDK's request timer ends with the headers, so a body that stalled read
 *       forever while the source monitor was held; every configured source owned a private
 *       {@link HttpClient} (a selector thread each) for as long as its job stayed loaded.</li>
 *   <li>TTL 0: concurrent renders queued on the monitor and then each re-ran the source.</li>
 * </ul>
 */
@WithJenkins
class ResourceLeakTest {

    /** Must equal {@code ShellSelectSource.TREE_MARKER_ENV}; a literal so this class also compiles against the old code. */
    private static final String MARKER_ENV = "SMART_BUILD_PARAMETER_TREE";
    private static final String READER_PREFIX = "smart-select-shell-";
    private static final long MIB = 1024 * 1024;

    @TempDir
    File tmp;

    // ---------------------------------------------------------------- probes

    private static void assumeLinuxShell() {
        assumeTrue(System.getProperty("os.name", "").toLowerCase().contains("linux") && new File("/bin/sh").exists(),
                "shell sources run on Linux-like controllers");
        assumeTrue(Files.isDirectory(Path.of("/proc/self")), "/proc is needed for the probes");
    }

    private static ShellSelectSource shell(String command, Integer timeoutSeconds, Integer ttl, Integer maxBytes) {
        return new ShellSelectSource(command, timeoutSeconds, ttl, maxBytes);
    }

    private static SmartSelectParameterDefinition select(String name, SmartSelectSource source) {
        return new SmartSelectParameterDefinition(name, "single", null, "", null, source, "");
    }

    private static HttpSelectSource http(String url, Integer timeoutSeconds) {
        return new HttpSelectSource(url, timeoutSeconds, null, null, null, null, null, null);
    }

    private static long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    /** Live processes that still carry the tree marker — i.e. leftovers of a shell execution. */
    private static List<Long> markedProcesses() throws IOException {
        List<Long> pids = new ArrayList<>();
        File[] entries = new File("/proc").listFiles();
        if (entries == null) {
            return pids;
        }
        for (File entry : entries) {
            if (!entry.getName().chars().allMatch(Character::isDigit) || entry.getName().isEmpty()) {
                continue;
            }
            try {
                String env = new String(Files.readAllBytes(new File(entry, "environ").toPath()), StandardCharsets.ISO_8859_1);
                if (env.contains(MARKER_ENV + "=")) {
                    pids.add(Long.parseLong(entry.getName()));
                }
            } catch (IOException ignored) {
                // someone else's process, already gone, or a zombie — none of them is ours any more
            }
        }
        return pids;
    }

    private static int openDescriptors() throws IOException {
        try (Stream<Path> fds = Files.list(Path.of("/proc/self/fd"))) {
            return (int) fds.count();
        }
    }

    private static long threadsNamed(String prefix) {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.isAlive() && t.getName().startsWith(prefix)).count();
    }

    private static long httpSelectorThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.isAlive() && t.getName().matches("HttpClient-\\d+-SelectorManager")).count();
    }

    /**
     * 'Z' and 'X' count as dead: in a container without an init process the orphans a tree kill
     * creates are never reaped by pid 1, so they stay around as zombies.
     */
    private static boolean isDead(long pid) throws IOException {
        Path stat = Path.of("/proc/" + pid + "/stat");
        if (!Files.exists(stat)) {
            return true;
        }
        String content = Files.readString(stat);
        int close = content.lastIndexOf(')');
        String state = content.substring(close + 2, close + 3);
        return "Z".equals(state) || "X".equals(state);
    }

    private static boolean waitUntilDead(long pid, long timeoutMs) throws IOException, InterruptedException {
        long until = System.currentTimeMillis() + timeoutMs;
        while (!isDead(pid) && System.currentTimeMillis() < until) {
            Thread.sleep(50);
        }
        return isDead(pid);
    }

    /** Signals are delivered asynchronously: give a tree that was just killed a moment to vanish. */
    private static void assertNothingLeft() throws Exception {
        long until = System.currentTimeMillis() + 5_000;
        while ((!markedProcesses().isEmpty() || threadsNamed(READER_PREFIX) > 0) && System.currentTimeMillis() < until) {
            Thread.sleep(50);
        }
        assertEquals(List.of(), markedProcesses(), "no process of the execution is left");
        assertEquals(0, threadsNamed(READER_PREFIX), "drain threads end with their execution");
    }

    private static long pidWritten(File pidFile) throws IOException {
        return Long.parseLong(Files.readString(pidFile.toPath()).trim());
    }

    // ---------------------------------------------------------------- TC-RES-001 … 004: shell source

    /** TC-RES-001: a timed-out command is killed together with every process it started. */
    @Test
    @Timeout(40)
    void timeoutKillsTheWholeProcessTree() throws Exception {
        assumeLinuxShell();
        File pidFile = new File(tmp, "child.pid");
        String command = "sleep 300 & echo $! > " + pidFile.getPath() + "; sleep 300";

        long start = System.nanoTime();
        SmartSelectSource.SmartSourceException e = assertThrows(SmartSelectSource.SmartSourceException.class,
                () -> shell(command, 1, 0, null).fetch(false));
        long ms = elapsedMs(start);

        assertTrue(e.getMessage().contains("within 1 second"), "timeout shown: " + e.getMessage());
        assertTrue(ms < 8_000, "the timeout path returns promptly, took " + ms + " ms");
        long child = pidWritten(pidFile);
        assertTrue(waitUntilDead(child, 5_000), "the child the command started (" + child + ") must not survive the timeout");
        assertNothingLeft();
    }

    /** TC-RES-002: a producer crossing maxOutputBytes is stopped at once — not drained until the timeout. */
    @Test
    @Timeout(40)
    void overLimitStopsTheProducerImmediately() throws Exception {
        assumeLinuxShell();
        assumeTrue(new File("/usr/bin/yes").exists() || new File("/bin/yes").exists(), "yes(1) is available");

        long start = System.nanoTime();
        SmartSelectSource.SmartSourceException e = assertThrows(SmartSelectSource.SmartSourceException.class,
                () -> shell("yes", 5, 0, 1024).fetch(false));
        long ms = elapsedMs(start);

        assertTrue(e.getMessage().contains("exceeds"), "over-limit shown: " + e.getMessage());
        assertTrue(ms < 3_000, "fail fast: stopped after " + ms + " ms, not the 5 s timeout");
        assertNothingLeft();
        System.out.printf("TC-RES-002 over-limit producer stopped after %d ms (timeout 5 s)%n", ms);
    }

    /**
     * TC-RES-003: the command returns but leaves a child running in the background, which keeps
     * the pipes open. Its own output is still used; the child is reaped instead of leaking it
     * plus two blocked threads and two descriptors.
     */
    @Test
    @Timeout(40)
    void backgroundChildLeftByTheCommandIsReaped() throws Exception {
        assumeLinuxShell();
        File pidFile = new File(tmp, "lingering.pid");
        String command = "sleep 300 & echo $! > " + pidFile.getPath() + "; printf ok";

        long start = System.nanoTime();
        List<String> options = shell(command, null, 0, null).fetch(false);
        long ms = elapsedMs(start);

        assertEquals(List.of("ok"), options, "the command's own output is what counts");
        assertTrue(ms < 3_000, "a bounded EOF grace, not a wait for the child: " + ms + " ms");
        long child = pidWritten(pidFile);
        assertTrue(waitUntilDead(child, 5_000), "the child left behind (" + child + ") is killed");
        assertNothingLeft();
        System.out.printf("TC-RES-003 lingering child reaped; the fetch took %d ms%n", ms);
    }

    /** One of each execution outcome: success, non-zero exit, over-limit, lingering child, timeout. */
    private void mixedRound(File dir) throws Exception {
        assertEquals(List.of("ok"), shell("printf ok", null, 0, null).fetch(false));
        assertThrows(SmartSelectSource.SmartSourceException.class, () -> shell("echo boom 1>&2; exit 3", null, 0, null).fetch(false));
        assertThrows(SmartSelectSource.SmartSourceException.class, () -> shell("yes", 5, 0, 1024).fetch(false));
        assertEquals(List.of("ok"), shell("sleep 300 & echo $! > " + new File(dir, "p").getPath() + "; printf ok", null, 0, null).fetch(false));
        assertThrows(SmartSelectSource.SmartSourceException.class, () -> shell("sleep 300 & echo $! > " + new File(dir, "t").getPath()
                + "; sleep 300", 1, 0, null).fetch(false));
    }

    /** A drain thread that never reaches EOF: read() blocks until the latch is opened. */
    private static ShellSelectSource.BoundedReader stuckReader(CountDownLatch release, String name) {
        return new ShellSelectSource.BoundedReader(new InputStream() {
            @Override
            public int read() throws IOException {
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return -1;
            }
        }, 16, name);
    }

    /**
     * TC-RES-009: a drain thread that does not end must never stretch the cleanup. Found on the
     * release build, where the first build-page render took 603 s — the lifetime of the
     * {@code sleep 600} a command had left behind: the lookup did not recognise the child (see
     * TC-RES-012), the drain threads stayed blocked in {@code read()}, and the wait for them
     * became an endless one — the remains of the budget went into {@code Thread.join} as
     * nanoseconds where milliseconds were expected, which is either {@code join(0)} (forever) or
     * a thousand seconds. Both drain positions are checked, in whichever order they are joined.
     */
    @Test
    @Timeout(30)
    void aDrainThreadThatDoesNotEndNeverStallsTheCleanup() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        ShellSelectSource.BoundedReader stuck = stuckReader(release, "stuck-test");
        ShellSelectSource.BoundedReader quick = new ShellSelectSource.BoundedReader(InputStream.nullInputStream(), 16, "quick-test");
        stuck.start();
        quick.start();
        long start = System.nanoTime();
        long first = 0;
        long both = 0;
        try {
            // Whichever of the two never ends: the budget is shared, and its remains never become a forever.
            ShellSelectSource.reapLeftovers(UUID.randomUUID().toString(), null, stuck, quick);
            first = elapsedMs(start);
            ShellSelectSource.reapLeftovers(UUID.randomUUID().toString(), null, quick, stuck);
            both = elapsedMs(start);
            assertTrue(first < 3_500, "bounded with the stuck reader joined first: " + first + " ms");
            assertTrue(both - first < 3_500, "bounded with the stuck reader joined second: " + (both - first) + " ms");
            assertTrue(both >= 3_500, "… and each cleanup did give its readers their two budgets: " + first + " ms + " + (both - first) + " ms");
        } finally {
            release.countDown();
            stuck.join(5_000);
        }
        assertFalse(stuck.isAlive(), "the test's own thread ends once its latch is opened");
        System.out.printf("TC-RES-009 cleanup with a reader that never ends: %d ms (stuck reader joined first), %d ms (joined second)%n",
                first, both - first);
    }

    /**
     * TC-RES-010: the cheap lookup only reads the environments of processes that started no
     * earlier than the execution, so a leftover it does not see survives the first reap and goes
     * on holding the pipes. That is what the 603 s render on the release build was made of. The
     * JDK closes its end of the pipes when the process exits — but not under a reader that is
     * inside {@code read()} at that moment (the stream's monitor is held; measured on Temurin 21:
     * such a reader stays blocked until the last writer is gone). A reader that does not end
     * within the budget therefore means a writer is still there and triggers a lookup everywhere;
     * this case proves that the lookup finds the leftover and that the real readers are released.
     * The blind spot is produced with a mark taken after the child had already started.
     */
    @Test
    @Timeout(40)
    void aLeftoverTheCheapLookupCannotSeeIsFoundByTheThoroughOne() throws Exception {
        assumeLinuxShell();
        String marker = UUID.randomUUID().toString();
        File pidFile = new File(tmp, "unseen.pid");
        // Prints at once and exits 300 ms later: the readers are inside read() when the shell exits.
        ProcessBuilder pb = new ProcessBuilder("/bin/sh", "-c",
                "sleep 300 & echo $! > " + pidFile.getPath() + "; printf ok; sleep 0.3");
        pb.environment().put(MarkedProcessReaper.MARKER_ENV, marker);
        Process proc = pb.start();
        ShellSelectSource.BoundedReader stdout = new ShellSelectSource.BoundedReader(proc.getInputStream(), 1024, "unseen-stdout");
        ShellSelectSource.BoundedReader stderr = new ShellSelectSource.BoundedReader(proc.getErrorStream(), 1024, "unseen-stderr");
        stdout.start();
        stderr.start();
        assertTrue(proc.waitFor(30, TimeUnit.SECONDS), "the command itself returns");
        long child = pidWritten(pidFile);
        try {
            Thread.sleep(300); // give a JDK that releases readers at the exit time to do so
            System.out.printf("TC-RES-010 real drain readers 300 ms after the exit: stdout %s, stderr %s (the leftover holds the pipes)%n",
                    stdout.isAlive() ? "blocked in read()" : "released", stderr.isAlive() ? "blocked in read()" : "released");

            Long now = MarkedProcessReaper.launchMark();
            assertNotNull(now, "procfs gives the tick clock");
            Long lateMark = now + 5; // taken after the child started, 50 ms later still
            assertEquals(0, MarkedProcessReaper.reap(marker, lateMark), "the cheap lookup does not see the child");
            assertFalse(isDead(child), "… so the child is still there, holding both pipes");

            // The real reader is the sensor when it counts; the one that never ends keeps the case
            // valid on a JDK that releases a reader at the exit (the fallback is due either way).
            CountDownLatch release = new CountDownLatch(1);
            ShellSelectSource.BoundedReader never = stuckReader(release, "stuck-test");
            never.start();
            long start = System.nanoTime();
            try {
                ShellSelectSource.reapLeftovers(marker, lateMark, stdout, never);
                assertTrue(elapsedMs(start) < 4_000, "bounded: " + elapsedMs(start) + " ms");
            } finally {
                release.countDown();
                never.join(5_000);
            }
            System.out.printf("TC-RES-010 leftover unseen by the cheap lookup: reaped by the thorough one, cleanup %d ms%n", elapsedMs(start));
            stdout.join(2_000);
            stderr.join(2_000);
            assertFalse(stdout.isAlive(), "the real stdout reader ends once the leftover is gone");
            assertFalse(stderr.isAlive(), "the real stderr reader ends once the leftover is gone");
            assertTrue(waitUntilDead(child, 5_000), "the thorough lookup found and killed the child (" + child + ")");
            assertNothingLeft();
        } finally {
            stdout.close();
            stderr.close();
            proc.destroyForcibly();
        }
    }

    /** TC-RES-004: descriptors, threads and processes are back at their baseline after every kind of execution. */
    @Test
    @Timeout(90)
    void nothingAccumulatesAcrossShellExecutions() throws Exception {
        assumeLinuxShell();
        assumeTrue(new File("/usr/bin/yes").exists() || new File("/bin/yes").exists(), "yes(1) is available");

        mixedRound(tmp); // warm-up: whatever the JVM initialises lazily belongs to the baseline
        Thread.sleep(500);
        int fdsBefore = openDescriptors();

        for (int i = 0; i < 6; i++) {
            mixedRound(tmp);
        }
        Thread.sleep(1_000);

        assertNothingLeft();
        int fdsAfter = openDescriptors();
        assertTrue(fdsAfter <= fdsBefore + 5,
                "open descriptors: " + fdsBefore + " before, " + fdsAfter + " after 6 mixed rounds (2 pipes + stdin per execution would be +30)");
        System.out.printf("TC-RES-004 descriptors %d → %d over 6 mixed rounds (30 executions)%n", fdsBefore, fdsAfter);
    }

    // ---------------------------------------------------------------- TC-RES-011 / 012: the environment race

    /**
     * TC-RES-011: a process publishes its environment at the very end of {@code execve}. Until
     * then {@code /proc/<pid>/environ} is empty or cut short, so such an environment is waited for
     * — and a complete one is taken as it is, marker or not.
     */
    @Test
    @Timeout(30)
    void anEnvironmentThatIsNotPublishedYetIsWaitedFor() throws Exception {
        Path file = Path.of("/proc/self/environ"); // never opened: the reader is replaced
        byte[] none = new byte[0];
        byte[] cutShort = {'X'};
        byte[] complete = "A=1\0SMART_BUILD_PARAMETER_TREE=x\0".getBytes(StandardCharsets.ISO_8859_1);
        List<byte[]> served = List.of(none, cutShort, none, complete);
        AtomicInteger calls = new AtomicInteger();
        byte[] env = MarkedProcessReaper.readEnviron(file, p -> served.get(Math.min(calls.getAndIncrement(), served.size() - 1)));
        assertTrue(MarkedProcessReaper.isPublished(env), "the lookup gets the complete block, not the first read");
        assertEquals(4, calls.get(), "re-read until the kernel published it");

        calls.set(0);
        long start = System.nanoTime();
        env = MarkedProcessReaper.readEnviron(file, p -> { calls.incrementAndGet(); return none; });
        long ms = elapsedMs(start);
        assertEquals(0, env.length, "a process without any environment is reported as what it is");
        assertTrue(ms >= MarkedProcessReaper.ENV_PUBLISH_WAIT_MS && ms < 10 * MarkedProcessReaper.ENV_PUBLISH_WAIT_MS,
                "… after a bounded wait: " + ms + " ms");
        assertTrue(calls.get() > 1, "… re-reading meanwhile: " + calls.get() + " reads");

        calls.set(0);
        env = MarkedProcessReaper.readEnviron(file, p -> { calls.incrementAndGet(); return "PATH=/bin\0".getBytes(StandardCharsets.ISO_8859_1); });
        assertEquals(1, calls.get(), "a complete environment without the marker is not re-read");
        System.out.printf("TC-RES-011 unpublished environment: re-read until published; never published: gave up after %d ms%n", ms);
    }

    /**
     * TC-RES-012: a command that returns right after forking a background child is that race in
     * the flesh. The lookup starts within a millisecond of the return and read the child's
     * environment before the kernel published it in about one of 400 executions (measured; caught
     * live as a 603 s build page). CPU contention widens the window, so every execution here must
     * still find and kill its child at once — not through the one-second fallback for a pipe that
     * is still held.
     */
    @Test
    @Timeout(180)
    void aChildForkedRightBeforeTheCommandReturnsIsAlwaysReaped() throws Exception {
        assumeLinuxShell();
        int burners = Math.min(2 * Runtime.getRuntime().availableProcessors(), 32);
        List<Thread> load = new ArrayList<>();
        for (int i = 0; i < burners; i++) {
            Thread spinner = new Thread(() -> {
                long x = 1;
                while (!Thread.currentThread().isInterrupted()) {
                    x = x * 6364136223846793005L + 1;
                }
            }, "cpu-load-" + i);
            spinner.setDaemon(true);
            spinner.start();
            load.add(spinner);
        }
        int executions = 300;
        int fallbacks = 0;
        long worst = 0;
        try {
            for (int i = 0; i < executions; i++) {
                long start = System.nanoTime();
                List<String> options = shell("printf ok; sleep 300 &", null, 0, null).fetch(false);
                long ms = elapsedMs(start);
                worst = Math.max(worst, ms);
                assertEquals(List.of("ok"), options, "execution " + i);
                if (ms >= 900) {
                    fallbacks++; // the fallback for a still-held pipe costs the whole first budget of a second
                }
                assertEquals(List.of(), markedProcesses(), "execution " + i + ": its child was not left behind (" + ms + " ms)");
                assertEquals(0, threadsNamed(READER_PREFIX), "execution " + i + ": no drain thread survives the fetch");
            }
        } finally {
            load.forEach(Thread::interrupt);
        }
        assertEquals(0, fallbacks, "every child was found by the first lookup (the slowest fetch took " + worst + " ms)");
        System.out.printf("TC-RES-012 %d executions forking a child right before returning, under %d spinning threads: every child reaped at once, slowest fetch %d ms%n",
                executions, burners, worst);
    }

    // ---------------------------------------------------------------- TC-RES-005 / 006: HTTP source

    /**
     * Headers go out, the body never completes. Every 100 ms one more byte is written so the
     * stub notices when the client hangs up (the next write then fails).
     */
    private static CountDownLatch stallingBody(StubServer stub) {
        CountDownLatch clientGone = new CountDownLatch(1);
        stub.on("/stall", exchange -> {
            try {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, 0); // chunked: headers first, end of body never
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write("[\"a\",".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    for (int i = 0; i < 300; i++) {
                        Thread.sleep(100);
                        out.write(' ');
                        out.flush();
                    }
                }
            } catch (IOException disconnected) {
                clientGone.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        return clientGone;
    }

    /** TC-RES-005: a body that stalls after the headers times out, and the exchange's connection is closed. */
    @Test
    @Timeout(60)
    void stalledBodyTimesOutAndClosesTheConnection() throws Exception {
        try (StubServer stub = new StubServer()) {
            CountDownLatch clientGone = stallingBody(stub);
            HttpSelectSource source = http(stub.base() + "/stall", 1);

            long start = System.nanoTime();
            SmartSelectSource.SmartSourceException e = assertThrows(SmartSelectSource.SmartSourceException.class,
                    () -> source.fetch(false));
            long ms = elapsedMs(start);
            assertTrue(e.getMessage().contains("within 1 second"), "timeout shown: " + e.getMessage());
            assertTrue(ms < 4_000, "a stalled body must not pin the caller: " + ms + " ms");
            assertTrue(clientGone.await(5, TimeUnit.SECONDS), "cancelling the exchange closes its connection");

            // Repeated stalls neither block later fetches nor accumulate anything, and the shared
            // client still serves a healthy endpoint afterwards.
            long selectors = httpSelectorThreads();
            for (int i = 0; i < 3; i++) {
                assertThrows(SmartSelectSource.SmartSourceException.class, () -> source.fetch(false));
            }
            stub.on("/fine", 200, "[\"fine\"]");
            assertEquals(List.of("fine"), http(stub.base() + "/fine", 1).fetch(false), "the shared client is unharmed");
            assertEquals(selectors, httpSelectorThreads(), "no selector thread per fetch");
            System.out.printf("TC-RES-005 stalled body: timed out after %d ms, connection closed, 4 stalls + 1 success later %d selector threads%n",
                    ms, httpSelectorThreads());
        }
    }

    /** TC-RES-006: configured sources share HTTP clients — one selector thread per connect-timeout value, however many sources. */
    @Test
    @Timeout(60)
    void httpClientsAreSharedAcrossSources() throws Exception {
        try (StubServer stub = new StubServer()) {
            stub.on("/array", 200, "[\"a\",\"b\"]");
            stub.on("/unauthorized", 401, "no");
            long before = httpSelectorThreads();

            List<HttpSelectSource> sources = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                sources.add(http(stub.base() + (i % 2 == 0 ? "/array" : "/unauthorized"), 10));
            }
            for (HttpSelectSource source : sources) {
                if (source.getUrl().endsWith("/array")) {
                    assertEquals(List.of("a", "b"), source.fetch(false));
                } else {
                    assertThrows(SmartSelectSource.SmartSourceException.class, () -> source.fetch(false));
                }
            }
            long after = httpSelectorThreads();
            assertTrue(after <= before + 1,
                    "selector threads: " + before + " before, " + after + " after 30 sources (one per source used to be kept for as long as the job stays loaded)");
            System.out.printf("TC-RES-006 HttpClient selector threads: %d → %d for 30 configured sources%n", before, after);
        }
    }

    // ---------------------------------------------------------------- TC-RES-007: TTL 0 under concurrency

    /** TC-RES-007: with TTL 0, callers overlapping one execution share it instead of each re-running the source in turn. */
    @Test
    @Timeout(40)
    void overlappingRendersOfAnUncachedSourceShareOneExecution() throws Exception {
        assumeLinuxShell();
        File marker = new File(tmp, "runs");
        String command = "sleep 1; echo x >> " + marker.getPath() + "; printf ok";
        ShellSelectSource source = shell(command, null, 0, null);
        assertEquals(0, source.getCacheTtlSeconds(), "uncached: the form re-evaluates on every render");

        int callers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<List<String>>> futures = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return source.fetch(false);
                }));
            }
            start.countDown();
            for (Future<List<String>> f : futures) {
                assertEquals(List.of("ok"), f.get(), "every overlapping render gets the options");
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, Files.readAllLines(marker.toPath()).size(), "one execution for 8 overlapping renders");

        source.fetch(false); // a later render still re-evaluates — TTL 0 keeps its meaning
        assertEquals(2, Files.readAllLines(marker.toPath()).size());
    }

    // ---------------------------------------------------------------- TC-RES-008: heap

    private static long usedHeapAfterGc() throws InterruptedException {
        for (int i = 0; i < 3; i++) {
            System.gc();
            Thread.sleep(150);
        }
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    private static int get(HttpClient client, String url) throws Exception {
        return client.sendAsync(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.discarding())
                .thenApply(HttpResponse::statusCode).get(30, TimeUnit.SECONDS);
    }

    /** TC-RES-008: hundreds of real page renders — uncached, failing and HTTP sources, plus the retry endpoint — retain no heap. */
    @Test
    @Timeout(240)
    void repeatedRendersDoNotRetainHeap(JenkinsRule r) throws Exception {
        assumeLinuxShell();
        try (StubServer stub = new StubServer()) {
            stub.on("/array", 200, "[\"a\",\"b\",\"c\"]");
            FreeStyleProject p = r.createFreeStyleProject();
            File marker = new File(tmp, "runs");
            p.addProperty(new ParametersDefinitionProperty(
                    new SmartBooleanParameterDefinition("GATE", true, "REGIONS", "controller"),
                    new SmartCheckboxParameterDefinition("REGIONS", "cn-north\ncn-south", "cn-north", ",", 1, "gated"),
                    new SmartSelectParameterDefinition("BR", "single", null, "", null,
                            shell("echo x >> " + marker.getPath() + "; printf 'main\\ndev'", null, 0, null), "uncached shell"),
                    new SmartSelectParameterDefinition("FAIL", "single", null, "", null,
                            shell("echo boom 1>&2; exit 3", null, 0, null), "failing shell"),
                    new SmartSelectParameterDefinition("SVC", "multiple", null, "", null,
                            http(stub.base() + "/array", null), "uncached http"),
                    new StringParameterDefinition("STR", "value", "native")));

            String base = r.getURL().toString();
            if (!base.endsWith("/")) {
                base += "/";
            }
            String form = base + "job/" + p.getName() + "/build";
            String reloadOk = base + "smart-build-parameter/reloadOptions?job=" + p.getName() + "&name=SVC";
            String reloadFail = base + "smart-build-parameter/reloadOptions?job=" + p.getName() + "&name=FAIL";
            List<String> urls = List.of(form, form, base + "job/" + p.getName() + "/", reloadOk, reloadFail);
            int formLoadsPerRound = 40; // two form loads per iteration
            int requestsPerRound = urls.size() * 20;

            ExecutorService clientThreads = Executors.newCachedThreadPool(t -> {
                Thread thread = new Thread(t);
                thread.setDaemon(true);
                return thread;
            });
            HttpClient client = HttpClient.newBuilder().executor(clientThreads).build();
            try {
                // The renders do what they are supposed to, before anything is measured.
                HttpResponse<String> page = client.sendAsync(HttpRequest.newBuilder(URI.create(form)).GET().build(),
                        HttpResponse.BodyHandlers.ofString()).get(30, TimeUnit.SECONDS);
                assertEquals(405, page.statusCode(), "core answers GET /build with 405 and the form");
                assertTrue(page.body().contains("smart-select"), "the smart widget is on the page");
                assertTrue(page.body().contains("boom"), "the failing source shows its inline error");
                assertEquals(200, get(client, reloadOk), "retry endpoint answers for the http source");
                assertEquals(200, get(client, reloadFail), "… and with the structured error for the failing one");

                int runsBefore = Files.readAllLines(marker.toPath()).size();
                long[] retained = new long[6];
                long start = System.nanoTime();
                for (int round = 0; round < retained.length; round++) {
                    for (int i = 0; i < 20; i++) {
                        for (String url : urls) {
                            get(client, url);
                        }
                    }
                    retained[round] = usedHeapAfterGc();
                }
                long ms = elapsedMs(start);
                int runsAfter = Files.readAllLines(marker.toPath()).size();
                System.out.printf("TC-RES-008 retained heap after GC per round (%d requests = %d build-page renders + 20 job pages + 40 retries): %s MiB; %d requests in %d ms%n",
                        requestsPerRound, formLoadsPerRound,
                        java.util.Arrays.toString(java.util.Arrays.stream(retained).map(v -> v / MIB).toArray()),
                        requestsPerRound * retained.length, ms);
                // Round 0 warms up Jenkins itself (Jelly/Metaclass caches, stapler routes); what is
                // retained after that must not grow with the number of renders.
                long growth = retained[retained.length - 1] - retained[1];
                assertTrue(growth < 16 * MIB, String.format(
                        "heap retained after GC grew by %.1f MiB between round 1 and round %d (%d requests)",
                        growth / (double) MIB, retained.length, requestsPerRound * (retained.length - 1)));
                assertEquals(formLoadsPerRound * retained.length, runsAfter - runsBefore,
                        "the uncached shell source really ran on every build-page render");
                assertNothingLeft();
            } finally {
                clientThreads.shutdownNow();
            }
        }
    }
}

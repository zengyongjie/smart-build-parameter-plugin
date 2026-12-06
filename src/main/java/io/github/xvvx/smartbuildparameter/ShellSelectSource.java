package io.github.xvvx.smartbuildparameter;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.Util;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * FR-3 (docs/REQUIREMENTS.md): options produced by a shell command executed on the Jenkins
 * controller with {@code /bin/sh -c} (decision D5 / NFR-2 — configure accordingly). The
 * command prints one option per output line; blank lines and trailing whitespace are removed.
 *
 * <p>Defensive bounds (FR-3 行为规范 4/5): wall-clock {@code timeoutSeconds}, output capped at
 * {@code maxOutputBytes} (over-limit is an error state, not silent truncation), and the
 * thread-safe TTL cache inherited from {@link SmartSelectSource}.</p>
 *
 * <p>Nothing an execution starts may outlive it (resource cases TC-RES-001…003 in
 * docs/TEST_PLAN.md): every process of the command is killed on timeout, over-limit and
 * interruption — the children too, not just the shell — and whatever the command left running
 * when it returned is reaped right after it ({@link MarkedProcessReaper}). A command must
 * therefore be self-contained; one that starts a background job loses it as soon as it exits.
 * The drain threads and pipe descriptors are released before {@link #doFetch()} returns, and
 * waiting for them is bounded: a writer that escapes both lookups holds up neither the render
 * nor the source (it is logged instead) — TC-RES-009 / TC-RES-010.</p>
 */
public class ShellSelectSource extends SmartSelectSource {

    private static final long serialVersionUID = 1L;

    static final int DEFAULT_TIMEOUT_SECONDS = 5;
    static final int DEFAULT_MAX_OUTPUT_BYTES = 64 * 1024;
    /** Pipeline symbol of this source (unique across Jenkins; see {@link DescriptorImpl}). */
    public static final String SYMBOL = "shellSource";
    /** How much of the command's stderr to keep for the inline error message. */
    private static final int STDERR_KEEP_BYTES = 2048;
    /** How often the running command is checked for the over-limit flag and the deadline. */
    private static final long POLL_MS = 50;
    /** Upper bound for the drain threads to wind down once their process tree is gone. */
    static final long DRAIN_JOIN_MS = 1_000;
    private static final Logger LOGGER = Logger.getLogger(ShellSelectSource.class.getName());

    private final String command;
    private final int timeoutSeconds;
    private final int cacheTtlSeconds;
    private final int maxOutputBytes;

    @DataBoundConstructor
    public ShellSelectSource(String command, Integer timeoutSeconds, Integer cacheTtlSeconds, Integer maxOutputBytes) {
        this.command = Util.fixNull(command);
        this.timeoutSeconds = timeoutSeconds == null || timeoutSeconds <= 0 ? DEFAULT_TIMEOUT_SECONDS : timeoutSeconds;
        this.cacheTtlSeconds = cacheTtlSeconds == null || cacheTtlSeconds < 0 ? 0 : cacheTtlSeconds;
        this.maxOutputBytes = maxOutputBytes == null || maxOutputBytes <= 0 ? DEFAULT_MAX_OUTPUT_BYTES : maxOutputBytes;
    }

    public String getCommand() {
        return command;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public int getCacheTtlSeconds() {
        return cacheTtlSeconds;
    }

    public int getMaxOutputBytes() {
        return maxOutputBytes;
    }

    @Override
    protected int cacheTtlSeconds() {
        return cacheTtlSeconds;
    }

    @Override
    @NonNull
    protected List<String> doFetch() throws SmartSourceException {
        if (command.trim().isEmpty()) {
            throw new SmartSourceException(Messages.ShellSelectSource_Command_empty());
        }
        return cleanOptions(runCommand());
    }

    private List<String> runCommand() throws SmartSourceException {
        String marker = UUID.randomUUID().toString();
        Long launched = MarkedProcessReaper.launchMark(); // nothing of this execution starts earlier
        Process proc;
        try {
            ProcessBuilder pb = new ProcessBuilder("/bin/sh", "-c", command);
            pb.environment().put(MarkedProcessReaper.MARKER_ENV, marker); // inherited by every child
            proc = pb.start();
        } catch (IOException e) {
            throw new SmartSourceException(Messages.ShellSelectSource_Failed_to_start(e.getMessage()));
        }
        BoundedReader stdout = new BoundedReader(proc.getInputStream(), maxOutputBytes, marker + "-stdout");
        BoundedReader stderr = new BoundedReader(proc.getErrorStream(), STDERR_KEEP_BYTES, marker + "-stderr");
        try {
            // Nothing is ever written to the command: close its stdin right away, so a command
            // that reads stdin sees EOF instead of waiting for it until the timeout.
            closeQuietly(proc.getOutputStream());
            stdout.start();
            stderr.start();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            boolean finished = false;
            try {
                // Poll instead of one waitFor(timeout): an over-limit producer is stopped as soon
                // as it crosses the line, not after it has been drained until the timeout.
                while (!(finished = proc.waitFor(POLL_MS, TimeUnit.MILLISECONDS))) {
                    if (stdout.isOverLimit() || System.nanoTime() >= deadline) {
                        break;
                    }
                }
            } catch (InterruptedException e) {
                abort(proc, marker, launched, stdout, stderr);
                Thread.currentThread().interrupt();
                throw new SmartSourceException(Messages.ShellSelectSource_Interrupted());
            }
            boolean overLimit = stdout.isOverLimit();
            if (!finished) { // the shell is still alive here and dies with everything it started
                abort(proc, marker, launched, stdout, stderr);
                throw new SmartSourceException(overLimit
                        ? Messages.ShellSelectSource_Output_too_large(maxOutputBytes)
                        : Messages.ShellSelectSource_Timeout(timeoutSeconds));
            }
            // The command returned. Whatever it left running goes now. Nothing downstream would
            // stop it: the JDK closes our end of the pipes when the process exits — unless a drain
            // thread is inside read() at that moment; such a thread then stays blocked for as long
            // as a leftover holds the other end, and the reaper thread of the JDK with it.
            reapLeftovers(marker, launched, stdout, stderr);
            if (overLimit) {
                throw new SmartSourceException(Messages.ShellSelectSource_Output_too_large(maxOutputBytes));
            }
            int exit = proc.exitValue();
            if (exit != 0) {
                String detail = firstLine(stderr.asString());
                throw new SmartSourceException(
                        Messages.ShellSelectSource_Exit_code(exit, detail.isEmpty() ? "" : ": " + detail));
            }
            return parseLines(stdout.asString());
        } finally {
            // Whatever happened, this execution keeps no pipe descriptor open (the readers close
            // their own stream when they end; this covers the paths where they never got there).
            stdout.close();
            stderr.close();
        }
    }

    /**
     * Ends an execution that did not finish: its process tree, the shell for certain, then the
     * drain threads.
     */
    private static void abort(Process proc, String marker, Long launched, BoundedReader stdout, BoundedReader stderr) {
        MarkedProcessReaper.reap(marker, launched); // children first, while their parent can still reap them
        proc.destroyForcibly(); // certainty about the shell itself, even where /proc is not readable
        awaitReaped(marker, stdout, stderr);
    }

    /**
     * Reaps what an execution that has returned left behind and waits for its drain threads —
     * never longer than the budget, whatever happens. Package-private for the tests of exactly that.
     */
    static void reapLeftovers(String marker, Long launched, BoundedReader stdout, BoundedReader stderr) {
        MarkedProcessReaper.reap(marker, launched);
        awaitReaped(marker, stdout, stderr);
    }

    /**
     * Waits for both drain threads within the budget. A writer that is still there although the
     * tree was reaped triggers a second, thorough lookup: the cheap one restricts itself to the
     * processes that started no earlier than the execution and is best effort, and a pipe that is
     * still held is what shows that something escaped it. What escapes both is logged: the render
     * is not held up by it, but the controller keeps that process.
     */
    private static void awaitReaped(String marker, BoundedReader stdout, BoundedReader stderr) {
        if (awaitDrained(stdout, stderr)) {
            return;
        }
        MarkedProcessReaper.reap(marker, null); // look everywhere
        if (!awaitDrained(stdout, stderr) && !Thread.currentThread().isInterrupted()) {
            // Neither lookup found a writer, yet one is there: a process whose environment could
            // not be read (another user, a hidden procfs). The render is not held up by it — but
            // the controller keeps it, and that should not go unnoticed.
            LOGGER.warning(() -> "A process that could not be identified still holds the output pipe of a shell"
                    + " option command (execution " + marker + "); its reader thread ends when that process exits."
                    + " Commands must not leave processes behind.");
        }
    }

    /**
     * Waits for both drain threads to end within one shared budget; false when either is still
     * alive afterwards. {@code Thread.join} takes MILLISECONDS and {@code join(0)} waits forever:
     * the remains of the budget are converted, and an exhausted budget skips the join.
     */
    private static boolean awaitDrained(BoundedReader stdout, BoundedReader stderr) {
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DRAIN_JOIN_MS);
        try {
            stdout.join(DRAIN_JOIN_MS);
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime());
            if (remainingMs > 0) {
                stderr.join(remainingMs);
            }
            return !stdout.isAlive() && !stderr.isAlive();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // the caller rethrows or handles the interruption
            return false;
        }
    }

    /** One option per line: trailing whitespace removed, blank lines dropped, order preserved, deduplicated. */
    private static List<String> parseLines(String output) {
        List<String> out = new ArrayList<>();
        for (String line : output.split("\r?\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !out.contains(trimmed)) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static String firstLine(String s) {
        String trimmed = s.trim();
        int nl = trimmed.indexOf('\n');
        return (nl >= 0 ? trimmed.substring(0, nl) : trimmed);
    }

    private static void closeQuietly(Closeable c) {
        try {
            c.close();
        } catch (IOException ignored) {
            // closing is all that matters
        }
    }

    /**
     * Drains a process stream in the background, keeping at most {@code limit} bytes, so the
     * process never blocks on a full pipe while the main thread waits for its exit. Setting
     * {@code overLimit} means MORE than {@code limit} bytes were seen (FR-3 超限 error state).
     * The thread ends on EOF or when its stream is closed from outside. EOF is not to be counted
     * on: a reader that is inside {@code read()} when the process exits stays there for as long as
     * a leftover holds the other end of the pipe (the JDK cannot close it under the reader), so
     * {@link #reapLeftovers} bounds the wait for these threads and never relies on their ending.
     */
    static final class BoundedReader extends Thread {

        private final InputStream in;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final int limit;
        private volatile boolean overLimit;
        private volatile boolean closed;

        BoundedReader(InputStream in, int limit, String name) {
            super("smart-select-shell-" + name);
            this.in = in;
            this.limit = limit;
            setDaemon(true);
        }

        @Override
        public void run() {
            byte[] buf = new byte[8192];
            try {
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() < limit) {
                        int take = Math.min(n, limit - out.size());
                        out.write(buf, 0, take);
                        if (take < n) {
                            overLimit = true;
                        }
                    } else {
                        overLimit = true; // keep draining, remember the overflow
                    }
                }
            } catch (IOException ignored) {
                // pipe closed under us — normal when the process is killed on timeout/over-limit
            } finally {
                close();
            }
        }

        /** Whether more than {@code limit} bytes were seen. */
        boolean isOverLimit() {
            return overLimit;
        }

        /** Releases the descriptor; idempotent, and safe while the thread is still blocked in read. */
        void close() {
            if (!closed) {
                closed = true;
                closeQuietly(in);
            }
        }

        String asString() {
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    /**
     * Symbol {@value ShellSelectSource#SYMBOL}: the shorter {@code shell} is already taken by core's
     * {@code hudson.tasks.Shell} builder, and in the Declarative {@code parameters {}} directive a
     * nested {@code shell(…)} call resolves to that one ("Invalid parameter timeoutSeconds").
     */
    @Extension
    @Symbol(ShellSelectSource.SYMBOL)
    public static class DescriptorImpl extends hudson.model.Descriptor<SmartSelectSource> {

        @Override
        public String getDisplayName() {
            return Messages.ShellSelectSource_DisplayName();
        }

        /** FR-3: the command is the one required source field. */
        public hudson.util.FormValidation doCheckCommand(@org.kohsuke.stapler.QueryParameter String command) {
            if (Util.fixNull(command).trim().isEmpty()) {
                return hudson.util.FormValidation.error(Messages.ShellSelectSource_Command_empty());
            }
            return hudson.util.FormValidation.ok();
        }
    }
}

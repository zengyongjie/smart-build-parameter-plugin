package io.github.xvvx.smartbuildparameter;

import hudson.util.ProcessTree;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Reaps the processes ONE shell execution left behind (resource cases TC-RES-001…003, 009…012 in
 * docs/TEST_PLAN.md).
 *
 * <p>The shell of an execution is started with {@link #MARKER_ENV} in its environment and every
 * process it spawns inherits it — so the processes of an execution can be told from everything
 * else on the controller even after the shell is gone and they were reparented to init, which is
 * exactly when {@code Process.destroy()} (the shell only) or a parent-child walk falls short.</p>
 *
 * <p>Finding them costs one small {@code /proc/<pid>/stat} read per process on the host: only
 * processes that started no earlier than the execution (both counted in the kernel's own tick
 * clock, so no adjustment of the wall clock is involved) are checked for the marker at all, so
 * the environments of long-lived processes are never read. A process publishes its environment at
 * the very end of {@code execve}; until then {@code /proc/<pid>/environ} is empty, and a child
 * forked a moment ago is still in that state when a command returns at once — such an environment
 * is waited for (see {@link #readEnviron}). Without a usable procfs (macOS) the process-tree API
 * of core matches the marker instead.</p>
 *
 * <p>Killing goes level by level from the deepest descendants up: SIGTERM, then at most
 * {@link #KILL_GRACE_MS}, then SIGKILL. A parent that is still alive reaps its children that
 * way, so no zombie is left behind in a PID namespace whose init does not reap (a container
 * without {@code --init}, a Pod whose pid 1 is Jenkins itself). Core's
 * {@link ProcessTree#killAll(Map)} cannot be used here: it gives every signalled process five
 * seconds to disappear after SIGTERM, and the zombie of an orphaned child never does.</p>
 */
final class MarkedProcessReaper {

    /** Environment variable whose value identifies the processes of one execution (visible to the command). */
    static final String MARKER_ENV = "SMART_BUILD_PARAMETER_TREE";
    /** SIGTERM, then at most this long, then SIGKILL — per killed tree, not per process. */
    static final long KILL_GRACE_MS = 500;
    /**
     * How long the environment of a process that has not published it yet is waited for, and how
     * often it is re-read. A complete environment block ends with the NUL of its last string.
     */
    static final long ENV_PUBLISH_WAIT_MS = 200;
    static final long ENV_PUBLISH_POLL_MS = 2;
    /** {@code PF_KTHREAD} in the flags field of {@code /proc/<pid>/stat}: a kernel thread has no environment at all. */
    private static final long PF_KTHREAD = 0x00200000L;
    /**
     * Both process start times and /proc/uptime are counted in USER_HZ ticks of 10 ms; the
     * uptime is printed with two decimals, hence a two-tick slack when comparing the two.
     */
    private static final long SLACK_TICKS = 2;
    private static final long POLL_MS = 10;
    private static final Path PROC = Path.of("/proc");
    private static final Logger LOGGER = Logger.getLogger(MarkedProcessReaper.class.getName());

    /** Whether this JVM can read procfs (Linux); without it neither the start times nor the marker are visible. */
    private static final boolean PROCFS = Files.isReadable(PROC.resolve("self").resolve("stat"));

    private MarkedProcessReaper() {
    }

    /** Reads a whole file; replaceable so that a test can serve an environment that is not published yet. */
    interface EnvReader {
        byte[] read(Path environ) throws IOException;
    }

    /**
     * Monotonic mark to take right before the command starts: the system uptime in kernel ticks.
     * Process start times are counted in the very same clock, so no adjustment of the wall clock
     * (NTP step, VM time sync) can make a just-started child look older than the execution.
     * Null without procfs; {@link #reap(String, Long)} then matches everywhere.
     */
    static Long launchMark() {
        if (!PROCFS) {
            return null;
        }
        try {
            String uptime = Files.readString(PROC.resolve("uptime"));
            return (long) (Double.parseDouble(uptime.trim().split(" ")[0]) * 100);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Kills every process that still carries {@code marker} and returns how many there were.
     * With a {@code launched} mark only processes that started after it are looked at; with null,
     * every process is. Best effort: never throws, so it can never mask the outcome of the execution.
     */
    static int reap(String marker, Long launched) {
        try {
            List<ProcessHandle> marked = find(marker, launched);
            kill(marked);
            return marked.size();
        } catch (RuntimeException e) {
            LOGGER.log(Level.FINE, e, () -> "could not reap the processes of a shell execution");
            return 0;
        }
    }

    // ---------------------------------------------------------------- finding

    private static List<ProcessHandle> find(String marker, Long launched) {
        List<ProcessHandle> marked = new ArrayList<>();
        if (!PROCFS) { // no procfs: let core match the marker (parses every environment)
            for (ProcessTree.OSProcess process : ProcessTree.get()) {
                if (process.hasMatchingEnvVars(Map.of(MARKER_ENV, marker))) {
                    ProcessHandle.of(process.getPid()).ifPresent(marked::add);
                }
            }
            return marked;
        }
        byte[] needle = (MARKER_ENV + "=" + marker).getBytes(StandardCharsets.ISO_8859_1);
        Long notBefore = launched == null ? null : launched - SLACK_TICKS;
        File[] entries = PROC.toFile().listFiles();
        if (entries == null) {
            return marked;
        }
        for (File entry : entries) {
            long pid = pidOf(entry.getName());
            if (pid < 0) {
                continue;
            }
            try {
                String[] stat = statFields(Files.readString(PROC.resolve(entry.getName()).resolve("stat")));
                Long started = startTicks(stat);
                // Gone, a zombie or a kernel thread: nothing of ours. Older than this execution: not ours.
                if (started == null || isKernelThread(stat) || (notBefore != null && started < notBefore)) {
                    continue;
                }
                if (contains(readEnviron(PROC.resolve(entry.getName()).resolve("environ"), Files::readAllBytes), needle)) {
                    ProcessHandle.of(pid).ifPresent(marked::add);
                }
            } catch (IOException | RuntimeException e) {
                // exited in the meantime, another user's process, procfs hidden for us — none of them is ours
            }
        }
        return marked;
    }

    /**
     * The environment of a process, waited for until the kernel has published it. A process gets
     * its environment at the very end of {@code execve}; until then the file is empty or cut
     * short, and a child the command forked a moment ago is still in that state when the command
     * returns at once — the lookup starts within a millisecond of that return, and one child in
     * about 400 escaped it that way (measured, and caught live: the child kept the pipes, the
     * drain threads stayed blocked, and a build page took the lifetime of that child). Normally
     * the environment shows up at the next read; the bound only matters for a process that has no
     * environment at all.
     */
    static byte[] readEnviron(Path environ, EnvReader reader) throws IOException {
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ENV_PUBLISH_WAIT_MS);
        while (true) {
            byte[] env = reader.read(environ);
            if (isPublished(env) || System.nanoTime() >= until) {
                return env;
            }
            try {
                Thread.sleep(ENV_PUBLISH_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); // the caller stops at its next blocking call
                return env;
            }
        }
    }

    /** A complete environment block ends with the NUL of its last string; an empty or cut short one may be unpublished. */
    static boolean isPublished(byte[] env) {
        return env.length > 0 && env[env.length - 1] == 0;
    }

    private static long pidOf(String name) {
        if (name.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < name.length(); i++) {
            if (!Character.isDigit(name.charAt(i))) {
                return -1;
            }
        }
        try {
            return Long.parseLong(name);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * The fields of {@code /proc/<pid>/stat} from the state (the 3rd) on, so {@code fields[0]} is
     * the state; null when the process is gone or a zombie (nothing left to kill). The line is
     * {@code pid (comm) state ppid …} where {@code comm} may contain spaces and parentheses, so
     * the fields are counted from the last closing one.
     */
    private static String[] statFields(String stat) {
        int state = stat.lastIndexOf(')') + 2;
        if (state < 2 || stat.length() <= state) {
            return null;
        }
        char status = stat.charAt(state);
        return (status == 'Z' || status == 'X') ? null : stat.substring(state).split(" ");
    }

    /** Start time in kernel ticks since boot — the 22nd field of the stat line; null when the line is unusable. */
    private static Long startTicks(String[] fields) {
        // fields[0] is field 3 (state); the start time is field 22
        return fields != null && fields.length > 19 ? Long.parseLong(fields[19]) : null;
    }

    /** {@code PF_KTHREAD} in the flags — the 9th field of the stat line. */
    private static boolean isKernelThread(String[] fields) {
        return fields != null && fields.length > 6 && (Long.parseLong(fields[6]) & PF_KTHREAD) != 0;
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- killing

    /** Levels of the killed tree, deepest first; SIGTERM per level, wait for it, SIGKILL what is left. */
    private static void kill(List<ProcessHandle> marked) {
        if (marked.isEmpty()) {
            return;
        }
        int[] depth = new int[marked.size()];
        for (int i = 0; i < depth.length; i++) {
            depth[i] = depth(marked.get(i));
        }
        Integer[] order = new Integer[marked.size()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Integer.compare(depth[b], depth[a]));

        boolean interrupted = false;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(KILL_GRACE_MS);
        for (int from = 0; from < order.length; ) {
            int to = from;
            while (to < order.length && depth[order[to]] == depth[order[from]]) {
                marked.get(order[to]).destroy(); // SIGTERM
                to++;
            }
            interrupted |= waitUntilGone(marked, order, from, to, deadline);
            for (int i = from; i < to; i++) {
                ProcessHandle process = marked.get(order[i]);
                if (!isGone(process)) {
                    process.destroyForcibly();
                }
            }
            from = to;
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Number of ancestors — deeper means "descendant of". */
    private static int depth(ProcessHandle process) {
        int depth = 0;
        for (ProcessHandle p = process.parent().orElse(null); p != null && depth < 1024; p = p.parent().orElse(null)) {
            depth++;
        }
        return depth;
    }

    /** True when the waiting was interrupted; the caller then skips straight to SIGKILL. */
    private static boolean waitUntilGone(List<ProcessHandle> marked, Integer[] order, int from, int to, long deadline) {
        try {
            while (System.nanoTime() < deadline) {
                boolean left = false;
                for (int i = from; i < to; i++) {
                    if (!isGone(marked.get(order[i]))) {
                        left = true;
                        break;
                    }
                }
                if (!left) {
                    return false;
                }
                Thread.sleep(POLL_MS);
            }
            return false;
        } catch (InterruptedException e) {
            return true;
        }
    }

    /**
     * A process that is dead for our purposes. Linux keeps a killed process visible until its
     * parent reaps it; such a zombie cannot be killed and is not waited for.
     */
    private static boolean isGone(ProcessHandle process) {
        if (!process.isAlive()) {
            return true;
        }
        if (!PROCFS) {
            return false; // no procfs (macOS): let the grace and SIGKILL decide
        }
        try {
            return statFields(Files.readString(PROC.resolve(Long.toString(process.pid())).resolve("stat"))) == null; // a zombie …
        } catch (NoSuchFileException e) {
            return true; // … or gone since isAlive()
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}

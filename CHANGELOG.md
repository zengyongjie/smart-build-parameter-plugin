# Changelog

## 0.1.1 (2026-12-06)

Maintenance release from a full-scenario re-verification of 0.1.0 — the automated suite, the
plugin lifecycle on a real controller, the full parameter matrix, resource probes inside the
controller JVM and real-browser scenarios. It fixes resource problems found on the way; every
one of them was reproduced by a failing test on the 0.1.0 sources first. The resource cleanup
itself was then re-verified on the release candidate, where one build page took 603 seconds:
root-caused, fixed and covered by four more cases before the release. No feature or syntax
changes.

### Fixed — resource safety (NFR-6)

- **Shell sources no longer leave processes behind.** On timeout, `destroyForcibly()` killed the
  shell only, so the children of a hung command stayed on the controller for good, and a command
  that started a background job left it behind on every render. An execution now tags its
  processes through the environment and kills the whole tree — children first, SIGTERM then
  SIGKILL — on timeout, over-limit and interruption, and reaps whatever is left once the command
  has returned. Consequence: a shell source must be self-contained; a background job it starts
  is killed when it returns (stated in the field help).
- **The cleanup of a shell source can no longer hold up a build page.** Found on the release
  candidate: one build page out of 20 took 603 s, the lifetime of the `sleep 600` a command had
  left behind. A process gets its environment at the very end of `execve`, and the processes of
  an execution are identified by an environment variable — when a command returns right after
  starting a background job, the lookup started within a millisecond and, in about one of 400
  such executions, read the child's environment before the kernel had published it. The child
  was not recognised, went on holding the output pipes, the drain threads stayed blocked in
  `read()`, and the wait for them had no bound (the remainder of the budget reached
  `Thread.join` as nanoseconds where milliseconds were expected). Now such an environment is
  waited for, the wait for the drain threads is bounded, a drain thread that stays blocked
  triggers a second lookup everywhere, and a writer that escapes both is logged as a warning.
- **A stalled HTTP body no longer holds the render thread.** The JDK's request timer ends with
  the response headers; a body that never completed was read forever while the source lock was
  held (measured: a 1-second timeout took 30.5 seconds). One deadline now covers connection,
  headers and body; on expiry the exchange is cancelled and its connection closed.
- **HTTP clients are shared.** Every configured HTTP source used to own an `HttpClient` — a
  selector thread and a connection pool each, for as long as the job stayed loaded (30 sources
  were 30 threads). Clients are now shared per connect-timeout value.
- **Concurrent page loads of an uncached source share one execution.** With
  `cacheTtlSeconds = 0`, overlapping renders queued on the source and then each re-ran it (8
  concurrent renders made 8 sequential executions). Callers that arrive while an execution is in
  flight now take its result.
- Output over `maxOutputBytes` stops the command at once instead of draining it until the
  timeout (5 s → 63 ms measured); the command's stdin is closed right after the start, so a
  command that reads stdin sees EOF instead of waiting for the timeout.
- Drain threads are named and release their pipe descriptors when their execution ends; the
  fetch never waits for them longer than its bounded cleanup.
- Clicking **Retry** twice quickly no longer starts two forced executions.

### Added

- `ResourceLeakTest` — 12 cases: process tree on timeout, over-limit, leftover children,
  descriptors and threads, stalled body, shared clients, in-flight sharing, heap over 600 real
  requests, bounded cleanup with a drain thread that never ends, the thorough second lookup,
  the environment of a just-started process, and 300 executions that fork a child right before
  returning.

### Changed

- Docs: REQUIREMENTS (FR-3 / FR-4 behavior rules, NFR-6, decisions D8 / D9), README resource
  notes, the shell-command help text, TEST_PLAN (EN-D record with before/after measurements
  and the final re-verification; EN-B record of a long-running instance upgraded from a
  pre-release build and the business suite run there).

## 0.1.0 (2026-12-06)

Initial release. All parameter types register both in Pipeline `parameters {}` and in the
job-config UI (*Add Parameter*), and behave like native parameters downstream (`params.NAME`
and the environment variable of the same name).

### Added

- **`smartBoolean`** — a checkbox that shows or hides other parameters (of any type, native
  included) on the Build With Parameters page. Hidden parameters are not submitted and are
  exempt from client-side validation; unknown names in `controls` are reported at config time.
- **`smartCheckbox`** — multi-select checkboxes. The submitted value is the selection joined
  with a configurable delimiter in selection order; `minSelected` client-side validation;
  config-time validation of delimiter conflicts, duplicate options and unknown defaults.
- **`smartSelect`** — a filterable single/multi dropdown whose options come from an option
  source evaluated when the build page renders:
  - `shellSource(command: …)` — one option per output line of a command run on the controller,
    with timeout, TTL cache and output-size limit;
  - `httpSource(url: …)` — GET request parsed as `jsonArray`, a simplified `jsonPath` or `textLines`,
    with Basic / Bearer authentication taken from the Jenkins credential store.
  A failing source renders an inline error with a **Retry** button instead of breaking the
  page; the parameter cannot be submitted in that state.
- **Modern Build With Parameters page** — card-style layout injected as progressive
  enhancement (no core template overridden). Kill switch:
  `-Dio.github.xvvx.smartbuildparameter.modernBuildPage=false`.
- **Modern build-history Parameters page** — true/false badges and per-selection chips plus the
  raw joined string; the remote API keeps the conventional `name`/`value` shape.
- English and Simplified Chinese UI texts (config forms, inline help, build page, history page).

### Security

- Shell sources (`shellSource`) run on the controller as the Jenkins process user; HTTP sources
(`httpSource`) are requested from the controller (SSRF surface) — both are configurable by
Job/Configure holders only.
- Secrets never leave the credential store and never appear in pages, logs or error messages.
- Option values and source errors are HTML-escaped on every page.
- The option-reload (Retry) endpoint requires Item/Build permission.

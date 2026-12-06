# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Overview

Jenkins plugin (`smart-build-parameter-plugin`, HPI packaging) providing smart build
parameter types for declarative pipelines. **Authoritative specs: `docs/REQUIREMENTS.md`
(FR-1…FR-6, decisions D1–D7) and `docs/TEST_PLAN.md` (TC-* cases) — keep code and docs in
sync.** Implemented: `SmartCheckboxParameterDefinition` (FR-2, symbol `smartCheckbox`),
`SmartBooleanParameterDefinition` (FR-1, symbol `smartBoolean`), and
`SmartSelectParameterDefinition` (FR-3, symbol `smartSelect`) with two sources:
`ShellSelectSource` (symbol `shellSource`) and `HttpSelectSource` (FR-4, symbol `httpSource`);
`SmartBuildParameterPageDecorator` (FR-5, modernized Build With Parameters page);
FR-6 done: build-history Parameters page modernization via `ParameterValue` subclasses
(`SmartBooleanParameterValue`, `SmartMultiParameterValue`) with their own `value.jelly`
(boolean badge; chips + raw joined string, `title` keeps full value for CSS truncation).

Standard Jenkins plugin stack:

- Parent POM `org.jenkins-ci.plugins:plugin` — supplies HPI packaging, SpotBugs,
  Surefire config, and the managed `jenkins-core` version.
- `io.jenkins.tools.bom:bom-${jenkins.baseline}.x` — manages test/plugin dependency
  versions. The `jenkins.baseline` property (currently 2.528, an LTS line) must stay
  in sync with the BOM artifact and with `jenkins.version` (`${jenkins.baseline}.3`);
  bump all together when updating.

## Toolchain

No JDK or Maven on the host PATH; Docker is available. Build with:

```bash
docker run --rm --user "$(id -u):$(id -g)" \
  -v "$PWD":/work -v "$HOME/.m2":/var/maven -w /work \
  maven:3.9-eclipse-temurin-21 \
  mvn -B -ntp -Dmaven.repo.local=/var/maven/repository <goals>
```

Reuse the host `~/.m2` mount — it already caches Jenkins artifacts from prior work.
If Maven and a JDK (17 or 21) have since been installed on the host, plain `mvn <goals>` works too.

Dependency downloads can STALL inside that container (direct TLS to repo.jenkins-ci.org from the
Docker bridge is flaky on this host; the host shell goes through a local proxy): a build sitting at
`--- smart-build-parameter-plugin:hpi ---` with no output, ~0 CPU and no new files under `~/.m2`
is hung in a socket read, not working. Kill it and add `--network host
-e HTTPS_PROXY=http://127.0.0.1:7897 -e HTTP_PROXY=http://127.0.0.1:7897 -e NO_PROXY=localhost,127.0.0.1`
plus `-U -Daether.connector.connectTimeout=15000 -Daether.connector.requestTimeout=90000` to `mvn`.
`.local/seed-and-verify.sh` (untracked) is the curl-seeding fallback.

## Common commands

Substitute `<goals>` in the command above (or run directly if Maven is installed):

- `verify` — compile, tests, SpotBugs (static analysis can fail the build)
- `test` — tests only
- `test -Dtest=SmartBooleanParameterDefinitionTest` — single test class; append
  `#configRoundtrip` for a single method
- `hpi:run` — local Jenkins controller at http://localhost:8080/jenkins with the plugin loaded
- `package` — installable `.hpi` in `target/`

Tests boot a real in-memory Jenkins per class (`JenkinsRule` via JUnit 5 `@WithJenkins`);
first runs are slow. A first-ever build downloads a lot of dependencies.

Live smoke (install / disable / enable / uninstall / reinstall + Declarative E2E + screenshots)
runs on a THROWAWAY container, never on the user's instance at `:8080`: `.local/e2e/run.sh`
(+ `reg-*.xml`, untracked) drives `sbp-reg` — the same `jenkins/jenkins:2.580.2-lts` image with
an empty JENKINS_HOME holding only this plugin's dependency closure + `workflow-aggregator`
(read `Plugin-Dependencies` manifests to compute it), anonymous admin, no setup wizard;
third-party HTTP comes from a host stub reached as `host.docker.internal:8099`. Create the
baseline jobs BEFORE copying the `.hpi` in (as `.jpi`, core warns on `.hpi`); every later step is
one REST call + `docker restart` — disable
`POST pluginManager/plugin/<shortName>/makeDisabled?value=true`, enable `…?value=false`,
uninstall `POST …/doUninstall`. curl needs `-g` for `tree=[…]` URLs and a cookie jar +
`Jenkins-Crumb` header for POSTs; `GET /build` is 405; `field-disabled` only exists after JS ran
(not in curl output); native-page DOM diffs are meaningful only after normalizing
`/static/<hash>`, `/adjuncts/<hash>` and the session crumb.

## Architecture

Extension point: parameter definitions extending `SimpleParameterDefinition` (jenkins-core,
`provided` scope) in `src/main/java/io/github/xvvx/smartbuildparameter/`, each with a nested
`DescriptorImpl` annotated `@Extension @Symbol("smart…")` to register in the job-config
"Add Parameter" dropdown and Pipeline `parameters {}`.

- `SmartBooleanParameterDefinition` (FR-1, `smartBoolean`): `BooleanParameterValue` semantics;
  `controls` = comma-separated names of parameters whose visibility it toggles on the build page.
- `SmartCheckboxParameterDefinition` (FR-2, `smartCheckbox`): multi-select; submitted value is
  the selection joined with `delimiter` (order preserved; browser submits list order, remote API
  array order or a pre-joined string).
- `SmartSelectParameterDefinition` (FR-3, `smartSelect`): dynamic dropdown; options come from a
  `SmartSelectSource` subclass (`AbstractDescribableImpl` + `Serializable`; the base owns the TTL
  cache — successes only, `synchronized` single-flight — `cleanOptions`, and a final
  `fetch(forceRefresh)`; subclasses implement `doFetch()`/`cacheTtlSeconds()`), selected in
  job-config's Advanced section via `f:dropdownDescriptorSelector`. Sources:
  `ShellSelectSource` (FR-3, `/bin/sh -c` on the controller) and `HttpSelectSource` (FR-4,
  `java.net.http.HttpClient`, parse modes jsonArray/jsonPath/textLines, credential-store
  basic/bearer auth). Options are evaluated server-side **at build-page render** (`index.jelly`
  stores one `getOptionsOrError()` result in a `j:set` — never call it twice per render); the
  widget (`js/smart-select.js` + `css/smart-select.css`) is progressive enhancement over radio /
  json-attribute checkbox controls; a source failure renders an inline error + Retry and **no
  `value` control** (so the parameter is not submitted). Retry fetches
  `/smart-build-parameter/reloadOptions?job=<fullName>&name=<param>` — a `RootAction`
  (`SmartSelectReloadAction`) that requires `Item.READ` **and `Item.BUILD`** (it re-runs the
  source, bypassing the TTL cache, so it is for people who may build), NOT a
  `/descriptorByName/` URL (that route 404s for nested `$DescriptorImpl` classes).
- `SmartBuildParameterPageDecorator` (FR-5): a `PageDecorator` whose `header.jelly` appends
  `css/smart-build-page.css` + `js/smart-build-page.js` (defer) when the request URI ends in
  `/build` (core's Build With Parameters form is `hudson/model/ParametersDefinitionProperty/index.jelly`,
  form selector `form[name="parameters"]`). The JS only ADDS classes (`sbpd-modern` on the form,
  `sbpd-card` per `div[name=parameter]`, `sbpd-actions` on the button bar) — never moves nodes,
  so it cannot fight the parameter scripts; the CSS is fully scoped under `.sbpd-modern`.
  Kill switch: system property `io.github.xvvx.smartbuildparameter.modernBuildPage=false`, read
  per render (script-console toggleable); when off, nothing is injected. Note: core's parameter
  submission itself requires core's hudson-behavior.js (buildFormTree) — a fully JS-disabled
  browser cannot submit core's parameter form either; the plugin's guarantee is "plugin resources
  404 / switch off ⇒ exactly the native page, still submittable".
- Data flow: job config (definition) → `createValue(...)` → parameter value →
  `ParametersAction` → build environment variable named after the parameter.
- Build-history Parameters page (FR-6): core's `ParametersAction/index.jelly` includes
  `value.jelly` per value **resolved by runtime type**, so plugin `ParameterValue` subclasses
  (`SmartBooleanParameterValue extends BooleanParameterValue`,
  `SmartMultiParameterValue extends StringParameterValue` — joined `value` inherited, ordered
  `choices` added, NOT `@Exported` so `api/json` keeps the plain name/value shape) get plugin
  views (badge / chips + raw string, `css/smart-values.css`, scoped `.sbpd-values`) while
  native types keep core rendering. `choices` is a plain `ArrayList` — XStream (build.xml
  persistence) cannot construct `List.of()`/immutable collections. `createValue(String)`
  re-splits a pre-joined value with `Pattern.quote(delimiter)` (增补 A makes it unambiguous);
  `createValue(req, jo)` with a STRING `value` (API-posted `json` or a single browser selection)
  must take the same re-split path — stuffing the whole string into `choices` as one element
  renders a giant chip on the history page (bug found by the full-matrix live simulation).
  equals/hashCode must extend the inherited ones when a field is added (SpotBugs
  EQ_DOESNT_OVERRIDE_EQUALS — StringParameterValue overrides equals, ParameterDefinition
  does not, which is why the definition classes skip it).
- Build page (index.jelly) markup follows core: `<div name="parameter">` + hidden
  `name` input + control(s) named `value`. Front-end behavior lives in
  `src/main/webapp/js/smart-params.js` + `js/smart-select.js`
  (served at `/plugin/smart-build-parameter-plugin/js/…`),
  included by each index.jelly; idempotent, progressive enhancement — no core templates are overridden.
- Config forms are Jelly: **use pure field binding**
  `<f:entry title="..." field="x"><f:textbox/></f:entry>` with a bare control — never explicit
  `name=`/`value="${it.x}"` attributes in parameter-definition config forms. In this context `it`
  resolves to the enclosing Project (a `${it.name}` textbox silently captures the *job* name), while
  core's `StringParameterDefinition` `parameter.*` prefix pattern only works for its legacy manual
  `Descriptor.newInstance` binding, not `@DataBoundConstructor`. `configRoundtrip` catches drift.
  Boolean HTML attributes (checked/disabled/…) must render via `${cond ? 'true' : null}` — Jelly
  omits null-valued attributes, but `checked="false"` still *exists*, and HTML attribute presence
  means checked (this once made every smartCheckbox option pre-selected on the build page).
  Enum/boolean fields with a spec default in views: plain radios via `<f:radio name="_.field"
  value="…">` (submits a bare string). Do NOT use `<f:radioBlock>` for plain enums — its
  block-control machinery submits `{"value": "…"}` objects that `@DataBoundConstructor` can't
  bind to a String. For a Boolean field whose spec default is true, keep the `Boolean` object
  type (Pipeline omission → null → default) and expose the view boolean under a DIFFERENT name
  (e.g. `isFilterableEnabled()`): in JEXL `${it.filterable}` binds to `getFilterable()`, which
  returns null, not to `isFilterable()`.
- `help*.html` files next to `config.jelly` provide the inline "?" help; `%key` i18n inside a
  jelly view resolves from `<viewbasename>.properties` / `_zh_CN.properties` beside it, while
  Java-side `Messages*.properties` (package level) feeds the localizer-generated `Messages` class.

## Conventions

- **Structured form submission (`buildFormTree` in hudson-behavior.js) is the contract for the
  build page**: bare checkboxes bind *booleans* — a checkbox that must submit its string value
  needs a `json="${value}"` attribute (unchecked ones are omitted; repeats become a JSONArray).
  Hiding a parameter block = set core's `field-disabled` attribute on its `div[name="parameter"]`
  (controls beneath contribute nothing — that is how "hidden ⇒ not submitted" (D1) is implemented);
  disabling inputs alone does NOT exclude them. `buildWithParameters` (remote API) rejects
  repeated parameter names for every type — multi-select needs the structured-form JSON or a
  pre-joined string. Live-E2E note: POSTing that JSON to `/job/x/build` must be urlencoded —
  `-d 'json={...}&Submit=Build'` (a raw JSON body → 400 "Nothing is submitted"); array values
  (`"value":["a","b"]`) work in the `json` field. On Pipeline, a parameter omitted from the
  submission falls back to its job-config default in `params.X` (workflow-cps fills defaults);
  its ParametersAction/history entry stays absent — D1 is about the *user's choice* not arriving.
- HtmlUnit tests: package is `org.htmlunit.*` (fork), not `com.gargoylesource.htmlunit`;
  `HtmlElement.getAttribute` returns `""` (not null) for missing attributes and there is no
  `getStyle()` — assert on the raw `style` attribute. Enable JS via
  `wc.getOptions().setJavaScriptEnabled(true)` to exercise smart-params.js (HtmlUnit fires
  `click`, not `change`, on checkbox clicks — the script listens to both). Clicking a control
  inside a `display:none` container (e.g. the smartSelect option list before opening the box)
  fires event handlers but does NOT apply the default action — open the box first, then click
  the option. And `r.buildAndAssertSuccess()` schedules a NEW build — after a form submission,
  wait (`r.waitUntilNoActivity()`) and assert on `p.getBuildByNumber(1)` instead. An `HtmlPage`
  reference is STALE once its window navigated elsewhere (`wc.goTo(...)`, a JSON `goTo`, …):
  clicking a button on it submits the raw form (`json=init`, server: "Failed to parse JSON:init")
  instead of running core's JS — re-open the page right before the click.
  `FalsifyingWebConnection` lives in `org.htmlunit.util` (not `org.htmlunit`) here; it is the
  way to simulate plugin-resource 404s while core JS keeps running. When clicking the Build
  button by XPath keep the defensive exclusion `not(contains(@class,'smart-select-confirm'))`
  — multiple-mode select boxes render plain buttons now, but a widget primary button must
  never be mistaken for Build (smart-build-page.js picks the LAST non-widget primary button
  for the `sbpd-actions` hook for the same reason). `JenkinsRule.WebClient.goTo` asserts
  text/html — for JSON URLs use the overload `goTo(url, "application/json")`. Read-only core
  rows on the parameters page render `<pre class="jenkins-readonly">value</pre>`
  (`f:possibleReadOnlyField`), not an input. A submit click that returns the page unchanged
  (e.g. 405 from the initial GET) means JS swallowed the click — log the POST in a
  `FalsifyingWebConnection` wrapper to tell client-side veto from server-side rejection.

- Adding a UI field: constructor param + getter, a `config.jelly` entry, a
  `help-<field>.html`, and extend the `configRoundtrip` test — that test exists to catch
  form/binding drift.
- Java 17 bytecode minimum (parent default). Keep code SpotBugs-clean; `verify` enforces it.
- Baseline API note: `EnvVars` is `hudson.EnvVars` on the 2.528 baseline (moved from `hudson.util.EnvVars`).
  JSON responses: `HttpResponses.okJSON(...)` does not exist on the bundled Stapler — return
  `new org.kohsuke.stapler.json.JsonHttpResponse(jsonObject)` instead (writes the object bare;
  HtmlUnit receives it as `UnexpectedPage`, read via `getInputStream()`). Shell sources: the
  process contract is NFR-6 — see the resource-safety bullet below; in short, never rely on
  `Process.destroyForcibly()` (kills the shell only) or on EOF to tell whether children are left.
- Credentials plugin API (BOM-resolved `org.jenkins-ci.plugins:credentials`, NOT the old
  `com.cloudbees.plugins` groupId in dependency declarations): with Spring Security, use
  `CredentialsProvider.lookupCredentialsInItemGroup(...)` / `lookupCredentialsInItem(...` —
  the deprecated `lookupCredentials` overloads still take `org.acegisecurity.Authentication`
  and won't accept `ACL.SYSTEM2`. `getId()`/`getDescription()` are NOT on the `Credentials`
  interface (use `IdCredentials` / `CredentialsNameProvider.name(c)`). Tests add credentials via
  `CredentialsProvider.lookupStores(j).iterator().next().addCredentials(Domain.global(), ...)`
  wrapped in `ACL.impersonate2(ACL.SYSTEM2, (Runnable) ...)` (the Runnable variant; checked
  exceptions must be rethrown as unchecked inside). Ternary `int`-constant/`Integer` mixing
  reboxes (SpotBugs BX_UNBOXING_IMMEDIATELY_REBOXED) — store `timeoutSeconds`-style fields as
  `int` with null/default normalization in the constructor. Pipeline nested describables need
  symbol-call syntax (`source: httpSource(url: '…')`); a plain map `[type: 'httpSource', ...]` is not resolved.
- **Symbols live in one global namespace** — `shell` is core's `hudson.tasks.Shell`, so a nested
  `shell(command: …, timeoutSeconds: 10)` resolved to that builder ("Invalid parameter
  timeoutSeconds") *only in Declarative* `parameters {}` (scripted `properties([...])` happened to
  resolve by type and hid it). Hence `shellSource` / `httpSource` (decision D7). The real
  directive is exercised by `DeclarativePipelineTest` — never validate a symbol change against
  scripted syntax alone.
- The parent POM enforces `access-modifier-checker`: never touch core-class public fields directly
  (e.g. use `StringParameterValue.getValue()`, not `.value`) — `verify` fails on violations.
- Pipeline test deps: the `properties` step comes from **`workflow-multibranch`** (class
  `JobPropertyStep`), `echo` from `workflow-basic-steps`, `sh`/`node` from
  `workflow-durable-task-step`; Declarative needs `org.jenkinsci.plugins:pipeline-model-definition`
  (test scope), the permission matrix `org.jenkins-ci.plugins:matrix-auth` (core no longer ships
  `hudson.security.ProjectMatrixAuthorizationStrategy`). Declare the top-level plugin artifacts
  only: the maven-hpi-plugin resolves their transitive *plugin* dependencies into
  `target/test-classes/test-dependencies/*.hpi`, which JenkinsRule installs (plain Maven
  transitives come with the artifact as usual).
- i18n: `${%Key}` in a `config.jelly` resolves from `config.properties` / `config_zh_CN.properties`
  beside the view (without them the raw key is shown). Keys must not contain `(` — Jelly parses
  `%Key (args)` as a MessageFormat pattern (`%Cache TTL (seconds)` became key `Cache TTL` + arg
  `seconds`), so use camelCase keys and keep punctuation in the properties value. Keys that do
  contain a space must escape it in the properties files (`Default\ Value=默认值`) — unescaped,
  Java ends the key at the first space and the title silently stays English. Inline help
  localizes as `help-<field>_zh_CN.html` next to `help-<field>.html` / `help_zh_CN.html`. The
  locale of Jelly `%keys` comes from the localizer `LocaleProvider`: in a running controller it
  follows the request's `Accept-Language` (live check: `curl -H 'Accept-Language: zh-CN'
  …/configure` shows the Chinese titles), under JenkinsRule it is the JVM default locale (pinned
  to English by the harness — the header has no effect there), so `LocalizationTest` flips
  `Locale.setDefault(...)` and restores it in a `finally`. Help fragments
  (`/descriptor/<described class>/help/<field>`, what core puts into `helpURL=`) are negotiated
  per request from `Accept-Language` even under JenkinsRule — set it on the `WebRequest`
  (`setAdditionalHeader`), not client-wide.
- In escape-by-default Jelly, `${h.escape(x)}` in body text escapes TWICE (the user sees
  `&lt;`). Use `h.escape` only where the output is not escaped again: `f:entry title=` /
  `description=` under `escapeEntryTitleAndDescription=false` (SECURITY-353 idiom). `f:checkbox
  title=` and plain `${...}` body text escape themselves.
- The build-page Retry button re-derives the job name from `location.pathname` in
  `smart-select.js` (`jobFullName`): the regex must tolerate the leading `/`, or every retry
  answers "Unknown job". `SecurityTest.retryRendersFetchedOptionsAsText` drives the real click →
  `fetch` → DOM path in HtmlUnit (request counted through a `WebConnectionWrapper`); the
  endpoint-only test cannot catch this class of bug.
- `GET job/x/build` answers **405** on purpose while rendering the form (core: HTTP agents must
  not mistake it for a successful trigger), and core shows that form to any reader — only the
  trigger (`buildWithParameters`) is permission-checked. Assert 403 on triggers, not on the form;
  a 403 comes back as `text/html`, so read it with `wc.goTo(url)` (no content type), and the 200
  JSON with the `goTo(url, "application/json")` overload.
  Security realms: `JenkinsRule.DummySecurityRealm`'s constructor is not public here — use
  `HudsonPrivateSecurityRealm(false, false, null)` + `createAccount(user, pass)`; `wc.login(user, pass)`
  works with it.
- **Resource safety (NFR-6, `ResourceLeakTest`, TC-RES-001…012)** — facts that were measured, not assumed:
  - What the JDK does with a child's pipes at exit (Temurin 21.0.12 / 21.0.13, measured, and read in
    `ProcessImpl.java`): the JVM's `process reaper` thread runs `ProcessPipeInputStream.processExited()`
    to close the JVM's end and swap in an empty stream — but that method is `synchronized` on the stream,
    and `BufferedInputStream.read()` holds the SAME monitor while it blocks in the pipe read. So a reader
    that is inside `read()` when the process exits stays blocked until the last writer closes the pipe
    (and pins the JDK's reaper thread, seen as `waiting for monitor entry` in a live thread dump); a
    reader that is NOT inside `read()` at that moment gets EOF on its next read. A probe whose reader
    happens to start after the exit shows "EOF at exit" — one such probe made it into this file once
    and was wrong; make the reader block BEFORE the exit (`printf ok; sleep 0.3`) to see the real
    behaviour. Either way EOF / a join timeout says NOTHING about processes the command left behind,
    and `Process.destroyForcibly()` kills only the shell. The shell source tags every execution with an
    env var (`MarkedProcessReaper.MARKER_ENV`, inherited by all descendants) and reaps by marker after
    EVERY exit, not only on timeout.
  - A process publishes its environment at the very END of `execve`; until then
    `/proc/<pid>/environ` is empty (or cut short — 1 byte was seen twice). The lookup starts within a
    millisecond of the command's return (`waitFor(50 ms)` returns AT the exit, it does not poll late),
    so for `cmd &` as the last step it reads that empty environment in about 1 of 400 executions
    (12/5000 in a faithful experiment, 1/306 live) and does not recognise the child → wait for it
    (`MarkedProcessReaper.readEnviron`: a complete block ends with NUL; bound 200 ms). Kernel threads
    have no environment at all — skip them by `PF_KTHREAD` (field 9 of the stat line), or the thorough
    lookup waits 200 ms per kthread on a host without a PID namespace. This race was the root cause of a
    603 s build page on the release candidate (TC-RES-011 / 012).
  - Do not use core's `ProcessTree.killAll(Map)` for that: `killRecursively()` waits up to
    `SoftKillWaitSeconds` (5 s) after SIGTERM for `/proc/<pid>/status` to vanish, and in a PID
    namespace whose pid 1 does not reap (the Maven test container, a Pod whose pid 1 is Jenkins) an
    orphan's zombie never does — a 1 s timeout took 6 s. Kill level by level (deepest first, TERM →
    ≤ 500 ms → KILL) so that living parents reap their children, and treat state `Z`/`X` as gone.
  - Reading every process's `environ` is expensive per fetch; `/proc/<pid>/stat` is cheap — filter
    by start time and read only the environments of processes that started after the execution began.
    Take the mark as `/proc/uptime` TICKS and compare it with field 22 of the stat line: the same
    kernel clock on both sides, no wall clock anywhere (a wall-clock filter was suspected of the
    603 s page and cleared by evidence — it is simply not needed).
  - `Thread.join(long)` takes MILLISECONDS. The first fix handed it the remainder of a NANOSECOND
    budget: `join(0)` (forever) when it was exhausted, ~1000 s otherwise — a leftover holding the
    pipe plus blocked drain threads then held a build page for the lifetime of that leftover. The
    wait for drain threads is now one shared bounded budget, converted, never allowed to become 0;
    a drain thread still blocked afterwards means a writer escaped the lookup and triggers the
    thorough one; what escapes both is logged (WARNING). TC-RES-009 checks BOTH drain positions —
    the bug only showed with the stuck reader joined SECOND.
  - When a test dies under `@Timeout`, surefire prints only `timed out after N seconds`: add a
    temporary watchdog thread that prints `testThread.getStackTrace()` every few seconds — it pointed
    at the exact `join` line in one run.
  - `java.net.http.HttpClient`: `HttpRequest.timeout` ends with the HEADERS; with
    `BodyHandlers.ofInputStream()` a body that stalls is read forever while the source monitor is
    held (a 1 s timeout took 30 s). Use `sendAsync` + `get(timeout)` + a bounded `BodySubscriber`,
    and `cancel(true)` on timeout — verified with a stub that sees the client hang up. Every
    `HttpClient` owns a selector thread + a connection pool for as long as it is referenced: never
    one per configured object (30 sources were 30 threads); share per connect-timeout value
    (`HttpSelectSource.CLIENTS`). Tests count threads named `HttpClient-<n>-SelectorManager`.
  - `fetch()` holds the source monitor while the source runs; without sharing, TTL 0 turns N
    concurrent renders into N sequential executions. Callers that arrived while an execution was
    running reuse its outcome (`Attempt.completedAtNanos >= arrivedNanos`).
- Probing processes inside a container: the probing `sh -c '… grep jenkins.war …'` carries the
  search word in its OWN command line (as do its `grep`/`tr` children) — match a prefix
  (`java*jenkins.war*`), and write `tr "\0" " "` (double quotes inside the single-quoted `sh -c`
  string; `"\\0"` translates backslash and `0`). `jcmd <pid> Thread.print|GC.heap_info` exists in
  the `jenkins/jenkins` image.
- Surefire selection: classes are comma-separated, methods of one class joined with `+`
  (`-Dtest=A,B`, `-Dtest=A#m1+m2`) — `-Dtest=A+B` silently runs NOTHING and the build is green, so
  always check that `Tests run:` appears. On the PowerShell → `wsl -- …` command line `-D…` goals
  get split (`-Dsurefire.failIfNoSpecifiedTests=false` arrived as
  `.failIfNoSpecifiedTests=false`): put Maven goals in a script file (`/tmp/sbp-build.sh`).
- `value.jelly` of a `ParameterValue` is the READ-ONLY history page only
  (`ParametersAction/index.jelly`, `readOnlyMode`); the build form is the definition's
  `index.jelly`. Pipeline **Replay has no parameter form** (workflow-cps `ReplayAction`:
  `form name="config"` with the script editor) — it resubmits the original `ParameterValue`s, so
  the scenario to test is "rerun keeps the smart values", not "form prefilled".
- `POST job/x/build` with the structured `json` answers **201 Created** unless the form's hidden
  `statusCode`/`redirectTo` inputs are part of the JSON.
- The usage-statistics footer is time-dependent: `UsageStatistics.footer.jelly` emits
  `#usage-stats-div` + the `footer-resources.js` adjunct (single-quoted `st:adjunct` output) only
  while a report is `due`, so two fetches of the same page seconds apart differ there. DOM
  comparisons normalize it away whether present or not (`.local/e2e/normalize.py`).
- Real-browser checks: `.local/e2e/browser.mjs` drives a private headless Chrome
  (`--remote-debugging-port`, own `--user-data-dir`) over CDP from Windows Node — real mouse events
  at element coordinates (click the `<label>`, not a possibly invisible input), `Input.insertText`
  after `.focus()`, alerts observed via `Page.javascriptDialogOpening` and dismissed with
  `Page.handleJavaScriptDialog`, `Memory.getDOMCounters` after `HeapProfiler.collectGarbage`. Stop
  that Chrome by matching the private profile dir in the command line (`Get-CimInstance
  Win32_Process`), never by image name.

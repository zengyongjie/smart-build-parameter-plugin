package io.github.xvvx.smartbuildparameter;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.CredentialsStore;
import com.cloudbees.plugins.credentials.domains.Domain;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.ParametersAction;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.StringParameterValue;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.HudsonPrivateSecurityRealm;
import hudson.security.ProjectMatrixAuthorizationStrategy;
import jenkins.model.Jenkins;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.htmlunit.Page;
import org.htmlunit.html.DomElement;
import org.htmlunit.html.HtmlCheckBoxInput;
import org.htmlunit.html.HtmlElement;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Security cases of docs/TEST_PLAN.md §6.
 *
 * <ul>
 *   <li>TC-SEC-002 (NFR-2③): hostile option values / source errors / parameter names reach the
 *       build page and the build-history page as <b>text</b> — escaped in the markup, never
 *       parsed as elements — on the server-rendered path, on the JavaScript retry path and for
 *       shell as well as HTTP sources.</li>
 *   <li>TC-SEC-003: the permission model. Read-only users get neither the build form nor a
 *       source re-run, and never see the credential picker; users who may build can use the
 *       build form and its retry endpoint; only Job/Configure unlocks the credential picker.</li>
 * </ul>
 */
@WithJenkins
class SecurityTest {

    /** Hostile option values: markup injection, attribute break-out, closing-tag injection. */
    private static final String SCRIPT = "<script>alert(1)</script>";
    private static final String IMG = "\"><img src=x onerror=alert(1)>";
    private static final String SVG = "</span><svg onload=alert(1)>";
    private static final String HOSTILE_NAME = "B<img src=x onerror=alert(1)>";

    @TempDir
    File tmp;

    /** Shell command printing each given line verbatim (none of the payloads contains a quote). */
    private static String shellPrinting(String... lines) {
        return "printf '%s\\n' " + Arrays.stream(lines).map(line -> "'" + line + "'")
                .collect(Collectors.joining(" "));
    }

    private static HtmlPage openBuildPage(JenkinsRule.WebClient wc, FreeStyleProject p) throws Exception {
        wc.getOptions().setJavaScriptEnabled(true);
        wc.setThrowExceptionOnFailingStatusCode(false); // the build form answers 405 on purpose
        return wc.goTo("job/" + p.getName() + "/build");
    }

    /**
     * NFR-2③: every payload reaches the page as text only — escaped in the markup, nothing
     * parsed as an element, no script body. The DOM checks are the real assertion; the markup
     * check additionally rules out un-escaped output that a browser might still tolerate.
     */
    private static void assertEscaped(HtmlPage page, String... escapedFragments) {
        String html = page.getWebResponse().getContentAsString();
        assertFalse(html.contains("<script>alert(1)</script>"), "raw script payload in the markup");
        assertFalse(html.contains("<img src=x onerror=alert(1)>"), "raw img payload in the markup");
        assertFalse(html.contains("<svg onload=alert(1)>"), "raw svg payload in the markup");
        for (String fragment : escapedFragments) {
            assertTrue(html.contains(fragment), "payload shown HTML-escaped: " + fragment);
        }
        assertNull(page.getFirstByXPath("//img[@src='x']"), "no injected <img> element");
        assertNull(page.getFirstByXPath("//svg[@onload]"), "no injected <svg> element");
        assertNull(page.getFirstByXPath("//script[contains(text(),'alert(1)')]"), "no injected script body");
    }

    private static HtmlElement parameterBlock(HtmlPage page, String name) {
        HtmlElement block = page.getFirstByXPath(
                "//div[@name='parameter'][.//input[@name='name' and @value='" + name + "']]");
        assertNotNull(block, "parameter block not found: " + name);
        return block;
    }

    /** The real Build button: the form's primary button (never a smartSelect box). */
    private static HtmlElement buildButton(HtmlPage page) {
        HtmlElement button = page.getFirstByXPath(
                "//form[@name='parameters']//button[contains(@class,'jenkins-button--primary')]");
        assertNotNull(button, "build button not found");
        return button;
    }

    private static int status(Page page) {
        return page.getWebResponse().getStatusCode();
    }

    @SuppressWarnings("unchecked")
    private static <T> T as(User user, Supplier<T> action) {
        Object[] out = new Object[1];
        ACL.impersonate2(user.impersonate2(), (Runnable) () -> out[0] = action.get());
        return (T) out[0];
    }

    // ---------------------------------------------------------------- TC-SEC-002

    /** Server-rendered build page: shell-sourced options, checkbox options, an inline error and a hostile parameter name. */
    @Test
    void buildPageEscapesHostileValues(JenkinsRule r) throws Exception {
        String command = shellPrinting(SCRIPT, IMG, SVG);
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(
                new SmartBooleanParameterDefinition(HOSTILE_NAME, false, "", "toggle"),
                new SmartCheckboxParameterDefinition("CK", SCRIPT + "\n" + IMG + "\nplain", SCRIPT, ",", 0, "checkbox"),
                new SmartSelectParameterDefinition("SEL", "single", null, SCRIPT, null,
                        new ShellSelectSource(command, null, null, null), "single"),
                new SmartSelectParameterDefinition("MSEL", "multiple", null, "", null,
                        new ShellSelectSource(command, null, null, null), "multiple"),
                new SmartSelectParameterDefinition("BAD", "single", null, "", null,
                        new ShellSelectSource("echo '" + SCRIPT + "' 1>&2; exit 1", null, null, null), "failing source")));

        try (JenkinsRule.WebClient wc = r.createWebClient()) {
            HtmlPage page = openBuildPage(wc, p);
            assertEscaped(page, "&lt;script&gt;alert(1)&lt;/script&gt;", "&lt;img src=x onerror=alert(1)&gt;",
                    "&lt;svg onload=alert(1)&gt;");

            // Escaping is display-only: every control still carries the exact value, so the
            // submission stays faithful to what the source produced.
            assertNotNull(page.getFirstByXPath("//input[@name='name' and @value='" + HOSTILE_NAME + "']"));
            assertNotNull(parameterBlock(page, "CK").getFirstByXPath(".//input[@type='checkbox' and @json='" + SCRIPT + "']"));
            assertNotNull(parameterBlock(page, "SEL").getFirstByXPath(".//input[@type='radio' and @value='" + SVG + "']"));
            assertNotNull(parameterBlock(page, "MSEL").getFirstByXPath(".//input[@type='checkbox' and @value='" + IMG + "']"));

            // A source failure echoes the command's stderr into the inline error — escaped too.
            HtmlElement error = (HtmlElement) parameterBlock(page, "BAD")
                    .getFirstByXPath(".//div[@data-smart-select-error='true']//span[@class='error']");
            assertNotNull(error, "inline error rendered");
            assertTrue(error.getTextContent().contains(SCRIPT), "stderr shown in the error: " + error.getTextContent());
        }
    }

    /** JavaScript retry path: options fetched after a retry are built from text nodes, not markup. */
    @Test
    void retryRendersFetchedOptionsAsText(JenkinsRule r) throws Exception {
        File marker = new File(tmp, "recovered");
        String command = "[ -f " + marker.getPath() + " ] && " + shellPrinting(SCRIPT, IMG, SVG) + " || exit 1";
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new SmartSelectParameterDefinition(
                "LATE", "single", null, "", null, new ShellSelectSource(command, null, null, null), "")));

        try (JenkinsRule.WebClient wc = r.createWebClient()) {
            List<String> reloadRequests = new ArrayList<>();
            wc.setWebConnection(new org.htmlunit.util.WebConnectionWrapper(wc) {
                @Override
                public org.htmlunit.WebResponse getResponse(org.htmlunit.WebRequest request) throws IOException {
                    if (request.getUrl().getPath().contains("reloadOptions")) {
                        reloadRequests.add(request.getUrl().toString());
                    }
                    return super.getResponse(request);
                }
            });
            HtmlPage page = openBuildPage(wc, p);
            HtmlElement block = parameterBlock(page, "LATE");
            assertNull(block.getFirstByXPath(".//input[@name='value']"), "error state renders no value control");

            assertTrue(marker.createNewFile(), "source recovers");
            ((HtmlElement) block.getFirstByXPath(".//button[contains(@class,'smart-select-retry')]")).click();
            wc.waitForBackgroundJavaScript(10_000);
            assertEquals(1, reloadRequests.size(), "the retry button fetched the reload endpoint once: " + reloadRequests);

            HtmlElement option = (HtmlElement) block.getFirstByXPath(
                    ".//label[contains(@class,'smart-select-option')]/span[text()='" + SCRIPT + "']");
            assertNotNull(option, "re-fetched option is rendered as text; block after the retry:\n" + block.asXml());
            assertEquals(SCRIPT, option.getTextContent());
            assertEquals(3, block.getByXPath(".//input[@name='value']").size(), "one control per fetched option");
            assertEquals(SCRIPT, ((HtmlElement) block.getFirstByXPath(".//input[@name='value' and @value='" + SCRIPT + "']"))
                    .getAttribute("json"), "structured-form value stays exact");
            assertNull(page.getFirstByXPath("//img[@src='x']"), "no injected <img> element after retry");
            assertNull(page.getFirstByXPath("//svg[@onload]"), "no injected <svg> element after retry");
        }
    }

    /** HTTP-sourced options (jsonArray and textLines) take the same escaped path. */
    @Test
    void httpSourcedOptionsAreEscaped(JenkinsRule r) throws Exception {
        try (StubServer stub = new StubServer()) {
            stub.on("/xss-array", 200, "[\"" + SCRIPT + "\",\"\\\"" + IMG.substring(1) + "\"]"); // → ["<script>…","\"><img …>"]
            stub.on("/xss-lines", 200, SCRIPT + "\n" + SVG + "\n");
            FreeStyleProject p = r.createFreeStyleProject();
            p.addProperty(new ParametersDefinitionProperty(
                    new SmartSelectParameterDefinition("AS_JSON", "single", null, "", null,
                            new HttpSelectSource(stub.base() + "/xss-array", null, null, null, null, "jsonArray", null, null), ""),
                    new SmartSelectParameterDefinition("AS_LINES", "multiple", null, "", null,
                            new HttpSelectSource(stub.base() + "/xss-lines", null, null, null, null, "textLines", null, null), "")));

            try (JenkinsRule.WebClient wc = r.createWebClient()) {
                HtmlPage page = openBuildPage(wc, p);
                assertEscaped(page, "&lt;script&gt;alert(1)&lt;/script&gt;", "&lt;img src=x onerror=alert(1)&gt;",
                        "&lt;svg onload=alert(1)&gt;");
                assertNotNull(parameterBlock(page, "AS_JSON").getFirstByXPath(".//input[@type='radio' and @value='" + IMG + "']"));
                assertNotNull(parameterBlock(page, "AS_LINES").getFirstByXPath(".//input[@type='checkbox' and @value='" + SVG + "']"));
            }
        }
    }

    /** Build-history Parameters page: submitted hostile values render as chips + raw string, escaped. */
    @Test
    void historyPageEscapesSubmittedValues(JenkinsRule r) throws Exception {
        String command = shellPrinting(SCRIPT, IMG);
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(
                new SmartCheckboxParameterDefinition("CK", SCRIPT + "\nplain\n", "", ",", 0, ""),
                new SmartSelectParameterDefinition("SEL", "single", null, SCRIPT, null,
                        new ShellSelectSource(command, null, null, null), ""),
                new SmartSelectParameterDefinition("MSEL", "multiple", null, "", null,
                        new ShellSelectSource(command, null, null, null), "")));

        try (JenkinsRule.WebClient wc = r.createWebClient()) {
            HtmlPage page = openBuildPage(wc, p);
            ((HtmlCheckBoxInput) parameterBlock(page, "CK").getFirstByXPath(".//input[@type='checkbox' and @json='" + SCRIPT + "']")).click();
            // The multiple-mode list starts hidden, and HtmlUnit only applies a click's default
            // action to visible controls: open the box before ticking the option.
            ((HtmlElement) parameterBlock(page, "MSEL").getFirstByXPath(".//button[contains(@class,'smart-select-box')]")).click();
            ((HtmlCheckBoxInput) parameterBlock(page, "MSEL").getFirstByXPath(".//input[@type='checkbox' and @value='" + IMG + "']")).click();
            buildButton(page).click();
            r.waitUntilNoActivity();

            ParametersAction action = p.getBuildByNumber(1).getAction(ParametersAction.class);
            assertNotNull(action, "form submission queued a build");
            assertEquals(SCRIPT, ((StringParameterValue) action.getParameter("CK")).getValue(), "the raw value is what the build received");
            assertEquals(SCRIPT, ((StringParameterValue) action.getParameter("SEL")).getValue());
            assertEquals(IMG, ((StringParameterValue) action.getParameter("MSEL")).getValue());

            HtmlPage params = wc.goTo("job/" + p.getName() + "/1/parameters/");
            assertEscaped(params, "&lt;script&gt;alert(1)&lt;/script&gt;", "&lt;img src=x onerror=alert(1)&gt;");
            assertNotNull(params.getFirstByXPath("//span[contains(@class,'sbpd-chip') and text()='" + SCRIPT + "']"));
            assertNotNull(params.getFirstByXPath("//span[contains(@class,'sbpd-chip') and text()='" + IMG + "']"));
            assertNotNull(params.getFirstByXPath("//code[contains(@class,'sbpd-raw') and @title='" + IMG + "']"),
                    "the title attribute keeps the exact value for the hover");
        }
    }

    // ---------------------------------------------------------------- TC-SEC-003

    /** TC-SEC-003: project matrix authorization (the real matrix-auth plugin) with three users. */
    @Test
    void permissionsGuardReloadAndCredentialPicker(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new SmartSelectParameterDefinition(
                "BR", "single", null, "", null, new ShellSelectSource("printf ok", null, null, null), "")));

        HudsonPrivateSecurityRealm realm = new HudsonPrivateSecurityRealm(false, false, null);
        r.jenkins.setSecurityRealm(realm);
        ProjectMatrixAuthorizationStrategy strategy = new ProjectMatrixAuthorizationStrategy();
        r.jenkins.setAuthorizationStrategy(strategy);
        User admin = realm.createAccount("admin", "admin");
        User viewer = realm.createAccount("viewer", "viewer");
        User builder = realm.createAccount("builder", "builder");
        strategy.add(Jenkins.ADMINISTER, admin.getId());
        strategy.add(Jenkins.READ, viewer.getId());
        strategy.add(Item.READ, viewer.getId());
        strategy.add(Jenkins.READ, builder.getId());
        strategy.add(Item.READ, builder.getId());
        strategy.add(Item.BUILD, builder.getId());

        CredentialsStore store = CredentialsProvider.lookupStores(r.jenkins).iterator().next();
        ACL.impersonate2(ACL.SYSTEM2, (Runnable) () -> {
            try {
                store.addCredentials(Domain.global(), new UsernamePasswordCredentialsImpl(
                        CredentialsScope.GLOBAL, "sec-003", "TC-SEC-003", "user", "pass"));
            } catch (IOException | hudson.model.Descriptor.FormException e) {
                throw new IllegalStateException(e);
            }
        });

        String reload = "smart-build-parameter/reloadOptions?job=" + p.getName() + "&name=BR";
        String buildPage = "job/" + p.getName() + "/build";
        String buildButton = "//form[@name='parameters']//button[contains(@class,'jenkins-button--primary')]";

        // Read-only: core renders the parameter form to any reader (GET /build ⇒ 405), but the
        // trigger behind its Build button is protected, and so is the source re-run.
        try (JenkinsRule.WebClient wc = r.createWebClient().login("viewer", "viewer")) {
            wc.getOptions().setJavaScriptEnabled(true);
            wc.setThrowExceptionOnFailingStatusCode(false);
            HtmlPage form = wc.goTo(buildPage);
            assertEquals(405, status(form), "core shows the form to readers too (405 = GET on the build form)");
            assertNotNull(form.getFirstByXPath("//form[@name='parameters']"), "the parameter form is rendered");
            assertEquals(403, status(wc.goTo("job/" + p.getName() + "/configure")), "no Item.CONFIGURE ⇒ no configure page");
            assertEquals(403, status(wc.goTo(reload)), "read-only user cannot re-run the source");
            // The real trigger — core's structured-form POST behind the Build button. Open the form
            // again first: the page object from before the navigation above is stale, and clicking a
            // stale page submits the raw form (json=init) instead of going through core's JS.
            ((HtmlElement) wc.goTo(buildPage).getFirstByXPath(buildButton)).click();
        }
        r.waitUntilNoActivity();
        assertNull(p.getBuildByNumber(1), "no Item.BUILD ⇒ submitting the form does not start a build");

        // May build: the build form, its Build button and the retry endpoint work; configuration stays closed.
        try (JenkinsRule.WebClient wc = r.createWebClient().login("builder", "builder")) {
            wc.getOptions().setJavaScriptEnabled(true);
            wc.setThrowExceptionOnFailingStatusCode(false);
            assertEquals(403, status(wc.goTo("job/" + p.getName() + "/configure")), "still no configure page");
            Page page = wc.goTo(reload, "application/json");
            assertEquals(200, status(page));
            assertTrue(new String(((org.htmlunit.UnexpectedPage) page).getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8).contains("ok"), "builder gets fresh options");
            HtmlPage form = wc.goTo(buildPage);
            assertEquals(405, status(form), "build form for builders");
            assertNotNull(form.getFirstByXPath("//form[@name='parameters']"), "the parameter form is rendered");
            // Pick the option the reload endpoint reported (open the list first — it starts hidden).
            ((HtmlElement) form.getFirstByXPath("//button[contains(@class,'smart-select-box')]")).click();
            ((HtmlElement) form.getFirstByXPath("//input[@type='radio' and @value='ok']")).click();
            ((HtmlElement) form.getFirstByXPath(buildButton)).click();
        }
        r.waitUntilNoActivity();
        var build = p.getBuildByNumber(1);
        assertNotNull(build, "the builder's form submission queued build #1");
        assertEquals("ok", ((StringParameterValue) build.getAction(ParametersAction.class).getParameter("BR")).getValue());

        // The credential picker only ever lists credentials for Job/Configure.
        HttpSelectSource.DescriptorImpl desc = new HttpSelectSource.DescriptorImpl();
        assertTrue(as(viewer, () -> desc.doFillCredentialsIdItems(p)).isEmpty(), "read-only user sees no credentials");
        assertTrue(as(builder, () -> desc.doFillCredentialsIdItems(p)).isEmpty(), "builder sees no credentials");
        assertEquals(2, as(admin, () -> desc.doFillCredentialsIdItems(p)).size(), "configurer: none-entry + the credential");
    }

    // ---------------------------------------------------------------- encoding (found by TC-FR4-003 review)

    /** What {@link HttpSelectSource.BoundedBody} made of a body: the text, or the failure. */
    private record Outcome(String text, Throwable failure, boolean cancelled) {
    }

    /** Drives a body collector exactly the way the HTTP client would (subscribe, chunks, complete). */
    private static Outcome collect(byte[] bytes, int chunkSize, int limit) {
        HttpSelectSource.BoundedBody body = new HttpSelectSource.BoundedBody(limit);
        boolean[] cancelled = {false};
        body.onSubscribe(new Flow.Subscription() {
            @Override
            public void request(long n) {
                // the collector asks for everything up front; nothing to deliver here
            }

            @Override
            public void cancel() {
                cancelled[0] = true;
            }
        });
        for (int pos = 0; pos < bytes.length; pos += chunkSize) {
            body.onNext(List.of(ByteBuffer.wrap(bytes, pos, Math.min(chunkSize, bytes.length - pos))));
        }
        body.onComplete();
        try {
            return new Outcome(new String(body.getBody().toCompletableFuture().get(5, TimeUnit.SECONDS),
                    StandardCharsets.UTF_8), null, cancelled[0]);
        } catch (ExecutionException e) {
            return new Outcome(null, e.getCause(), cancelled[0]);
        } catch (InterruptedException | TimeoutException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Multi-byte UTF-8 sequences that straddle a chunk boundary must survive: the body is
     * decoded once after it is complete. (Decoding per chunk used to corrupt CJK option values.)
     */
    @Test
    void multiByteSequencesSurviveChunkBoundaries() {
        String body = "华东-上海-生产\n华南-广州-预发\n" + "汉".repeat(4000); // 12000+ bytes of 3-byte sequences
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        assertEquals(body, collect(bytes, 8192, 64 * 1024).text());
        assertEquals(body, collect(bytes, 1, 64 * 1024).text(), "byte-at-a-time chunks");

        // Over the limit: the download is cancelled at once and the buffered bytes are dropped.
        Outcome over = collect(bytes, 8192, 4096);
        assertTrue(over.failure() instanceof HttpSelectSource.BodyTooLargeException, "over-limit ⇒ failure: " + over.failure());
        assertTrue(over.cancelled(), "the subscription is cancelled, so the connection is released");
        assertTrue(HttpSelectSource.translate(over.failure(), 10, 4096).getMessage().contains("exceeds"));

        // A failure while reading the body is reported, not swallowed as an empty option list.
        HttpSelectSource.BoundedBody broken = new HttpSelectSource.BoundedBody(64 * 1024);
        broken.onSubscribe(new Flow.Subscription() {
            @Override
            public void request(long n) {
            }

            @Override
            public void cancel() {
            }
        });
        broken.onError(new IOException("connection reset"));
        Throwable failure = assertThrows(ExecutionException.class,
                () -> broken.getBody().toCompletableFuture().get(5, TimeUnit.SECONDS)).getCause();
        assertTrue(HttpSelectSource.translate(failure, 10, 64 * 1024).getMessage().contains("IOException"),
                "names the failure: " + failure);
    }
}

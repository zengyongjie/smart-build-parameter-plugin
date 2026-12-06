package io.github.xvvx.smartbuildparameter;

import hudson.model.ParametersDefinitionProperty;
import java.util.List;
import org.htmlunit.html.HtmlCheckBoxInput;
import org.htmlunit.html.HtmlElement;
import org.htmlunit.html.HtmlPage;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Declarative Pipeline coverage (§2.1 "声明式 Pipeline {@code parameters {}} 指令直接使用全部新类型",
 * acceptance FR-1 #4 / FR-3 #6 / FR-4 #6). The other test classes exercise the symbols through
 * the scripted {@code properties(parameters(...))} call; this one runs the real
 * {@code pipeline { parameters { … } }} directive for all four types, then submits the build
 * form the directive produced.
 */
@WithJenkins
class DeclarativePipelineTest {

    private static final String REPORT = "approved=${params.DEPLOY_APPROVED} regions=${params.REGIONS}"
            + " branch=${params.BRANCH} version=${params.VERSION}";

    private static String pipeline(String httpLinesStub) {
        return "pipeline {\n"
                + "  agent any\n"
                + "  parameters {\n"
                + "    smartBoolean(name: 'DEPLOY_APPROVED', defaultValue: true, controls: 'EXTRA,REGIONS',\n"
                + "                 description: 'approve the deployment')\n"
                + "    smartCheckbox(name: 'REGIONS', options: 'cn-north\\ncn-south', defaultChecked: 'cn-north',\n"
                + "                  delimiter: ',', minSelected: 1, description: 'deploy regions')\n"
                + "    smartSelect(name: 'BRANCH', selectMode: 'single', filterable: true, defaultValue: 'main',\n"
                + "                description: 'branch',\n"
                + "                source: shellSource(command: 'printf \"main\\\\ndev\"', timeoutSeconds: 10, cacheTtlSeconds: 60))\n"
                + "    smartSelect(name: 'VERSION', selectMode: 'multiple', delimiter: ',', description: 'versions',\n"
                + "                source: httpSource(url: '" + httpLinesStub + "', responseType: 'textLines'))\n"
                + "  }\n"
                + "  stages {\n"
                + "    stage('report') {\n"
                + "      steps { echo \"" + REPORT + "\" }\n"
                + "    }\n"
                + "  }\n"
                + "}";
    }

    private static HtmlElement parameterBlock(HtmlPage page, String name) {
        HtmlElement block = page.getFirstByXPath(
                "//div[@name='parameter'][.//input[@name='name' and @value='" + name + "']]");
        assertNotNull(block, "parameter block not found: " + name);
        return block;
    }

    /** `pipeline { parameters { … } }` defines every type with all of its fields, and the form it produces submits. */
    @Test
    void declarativeParametersDirectiveRegistersAllTypes(JenkinsRule r) throws Exception {
        r.createOnlineSlave();
        try (StubServer stub = new StubServer()) {
            stub.on("/lines", 200, "v1\nv2\nv3\n");
            WorkflowJob p = r.jenkins.createProject(WorkflowJob.class, "declarative");
            p.setDefinition(new CpsFlowDefinition(pipeline(stub.base() + "/lines"), true));
            r.assertBuildStatusSuccess(r.buildAndAssertSuccess(p)); // run #1 registers the parameters

            ParametersDefinitionProperty prop = p.getProperty(ParametersDefinitionProperty.class);
            assertNotNull(prop, "the parameters directive registered the job property");

            SmartBooleanParameterDefinition gate = assertInstanceOf(SmartBooleanParameterDefinition.class,
                    prop.getParameterDefinition("DEPLOY_APPROVED"));
            assertTrue(gate.isDefaultValue());
            assertEquals(List.of("EXTRA", "REGIONS"), gate.getControlList());
            assertEquals("approve the deployment", gate.getDescription());

            SmartCheckboxParameterDefinition regions = assertInstanceOf(SmartCheckboxParameterDefinition.class,
                    prop.getParameterDefinition("REGIONS"));
            assertEquals(List.of("cn-north", "cn-south"), regions.getOptionList());
            assertEquals(1, regions.getMinSelected());
            assertEquals(",", regions.getDelimiter());

            SmartSelectParameterDefinition branch = assertInstanceOf(SmartSelectParameterDefinition.class,
                    prop.getParameterDefinition("BRANCH"));
            assertEquals("single", branch.getSelectMode());
            assertTrue(branch.isFilterable());
            assertEquals("main", branch.getDefaultValue());
            ShellSelectSource shell = assertInstanceOf(ShellSelectSource.class, branch.getSource());
            assertEquals("printf \"main\\ndev\"", shell.getCommand());
            assertEquals(10, shell.getTimeoutSeconds());
            assertEquals(60, shell.getCacheTtlSeconds());

            SmartSelectParameterDefinition version = assertInstanceOf(SmartSelectParameterDefinition.class,
                    prop.getParameterDefinition("VERSION"));
            assertTrue(version.isMultiple());
            HttpSelectSource http = assertInstanceOf(HttpSelectSource.class, version.getSource());
            assertEquals(stub.base() + "/lines", http.getUrl());
            assertEquals("textLines", http.getResponseType());

            // The build form produced by the directive submits like any other.
            try (JenkinsRule.WebClient wc = r.createWebClient()) {
                wc.getOptions().setJavaScriptEnabled(true);
                wc.setThrowExceptionOnFailingStatusCode(false); // the build form answers 405 on purpose
                HtmlPage page = wc.goTo("job/" + p.getName() + "/build");
                assertNotNull(parameterBlock(page, "VERSION").getFirstByXPath(".//input[@type='checkbox' and @value='v3']"),
                        "HTTP options evaluated at render");
                // Gate defaults to checked ⇒ REGIONS visible; the unknown name EXTRA is simply ignored.
                assertFalse(parameterBlock(page, "REGIONS").hasAttribute("field-disabled"), "gate on ⇒ controlled parameter visible");
                ((HtmlCheckBoxInput) parameterBlock(page, "REGIONS").getFirstByXPath(
                        ".//input[@type='checkbox' and @value='cn-south']")).click();

                // Open the dropdowns before picking (the lists start hidden).
                ((HtmlElement) parameterBlock(page, "BRANCH").getFirstByXPath(".//button[contains(@class,'smart-select-box')]")).click();
                ((HtmlElement) parameterBlock(page, "BRANCH").getFirstByXPath(".//input[@type='radio' and @value='dev']")).click();
                ((HtmlElement) parameterBlock(page, "VERSION").getFirstByXPath(".//button[contains(@class,'smart-select-box')]")).click();
                ((HtmlElement) parameterBlock(page, "VERSION").getFirstByXPath(".//input[@type='checkbox' and @value='v3']")).click();
                ((HtmlElement) parameterBlock(page, "VERSION").getFirstByXPath(".//input[@type='checkbox' and @value='v2']")).click();

                HtmlElement build = page.getFirstByXPath(
                        "//form[@name='parameters']//button[contains(@class,'jenkins-button--primary')]");
                assertNotNull(build, "build button not found");
                build.click();
                r.waitUntilNoActivity();

                WorkflowRun run = p.getBuildByNumber(2);
                assertNotNull(run, "the form submission queued build #2");
                // (checkbox selections are submitted in list order, v2 before v3, regardless of click order)
                r.assertLogContains("approved=true regions=cn-north,cn-south branch=dev version=v2,v3", run);
            }
        }
    }
}

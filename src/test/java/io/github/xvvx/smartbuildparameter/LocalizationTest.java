package io.github.xvvx.smartbuildparameter;

import hudson.model.FreeStyleProject;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.StringParameterDefinition;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.htmlunit.html.DomElement;
import org.htmlunit.html.HtmlElement;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * NFR-5 (UI 文案资源化，一期提供 zh_CN 与英文): the job-config form titles, the "?" help
 * fragments and the build-page widget texts all exist in both languages and are picked up.
 *
 * <p>Jenkins resolves the locale through the localizer's {@code LocaleProvider}. Under JenkinsRule
 * that is the JVM default locale (the harness pins it to English and the request's
 * {@code Accept-Language} has no effect), so this test switches the default locale; a running
 * controller installs a request-aware provider instead — that path is verified against the real
 * instance with {@code curl -H 'Accept-Language: zh-CN'} (TEST_PLAN, TC-NFR5-001 live part).</p>
 */
@WithJenkins
class LocalizationTest {

    private static final Pattern CJK = Pattern.compile("[\\x{4e00}-\\x{9fff}]");

    /** Distinctive titles of the five config.jelly views (English bundle = the keys themselves). */
    private static final List<String> EN_TITLES = List.of(
            "Controls", "Default Checked", "Minimum Selected", "Select Mode", "Source",
            "Timeout (seconds)", "Cache TTL (seconds)", "Max Output (bytes)", "Response Type", "Authentication", "Credential");
    private static final List<String> ZH_TITLES = List.of(
            "控制参数", "默认勾选", "最少勾选数", "选择模式", "取值来源",
            "超时（秒）", "缓存有效期（秒）", "输出上限（字节）", "响应类型", "认证方式", "凭证");

    private static FreeStyleProject allTypes(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(
                new SmartBooleanParameterDefinition("GATE", true, "TARGET", "gate"),
                new StringParameterDefinition("TARGET", "x", "controlled"),
                new SmartCheckboxParameterDefinition("CK", "a\nb", "a", ",", 1, "checkbox"),
                new SmartSelectParameterDefinition("SEL_S", "single", null, "", null,
                        new ShellSelectSource("printf a", null, null, null), "shell source"),
                new SmartSelectParameterDefinition("SEL_H", "multiple", null, "", null,
                        new HttpSelectSource("http://127.0.0.1:1/x", null, null, "none", "", null, null, null),
                        "http source")));
        return p;
    }

    private static JenkinsRule.WebClient client(JenkinsRule r) {
        JenkinsRule.WebClient wc = r.createWebClient();
        wc.setThrowExceptionOnFailingStatusCode(false); // the build form answers 405 on purpose
        return wc;
    }

    /** help URLs of this plugin's "?" buttons on the page (core renders {@code <a class="jenkins-help-button" helpURL=…>}). */
    private static List<String> pluginHelpUrls(HtmlPage page) {
        List<String> urls = new ArrayList<>();
        for (DomElement a : page.<DomElement>getByXPath("//a[contains(@class,'jenkins-help-button')]")) {
            String url = a.getAttribute("helpURL");
            if (url.contains("smartbuildparameter") && !urls.contains(url)) {
                urls.add(url);
            }
        }
        return urls;
    }

    /**
     * Every "?" fragment of this plugin answers 200 and is written in the requested language.
     * Help fragments are negotiated per request ({@code Descriptor.doHelp} reads the request's
     * {@code Accept-Language}), unlike Jelly {@code %keys}, which follow the LocaleProvider.
     */
    private static void assertHelpLanguage(JenkinsRule r, JenkinsRule.WebClient wc, List<String> urls, boolean chinese) throws Exception {
        for (String url : urls) {
            // context-absolute, exactly as rendered into the page's helpURL attribute
            org.htmlunit.WebRequest request = new org.htmlunit.WebRequest(new java.net.URL(r.getURL(), url));
            request.setAdditionalHeader("Accept-Language", chinese ? "zh-CN" : "en-US");
            HtmlPage fragment = (HtmlPage) wc.getPage(request);
            String body = fragment.getWebResponse().getContentAsString();
            assertEquals(200, fragment.getWebResponse().getStatusCode(), "help fragment reachable: " + url);
            assertFalse(body.isBlank(), "non-empty help fragment: " + url);
            if (chinese) {
                assertTrue(CJK.matcher(body).find(), "zh_CN help fragment for " + url + ": " + body);
            } else {
                assertFalse(CJK.matcher(body).find(), "English help fragment for " + url);
            }
        }
    }

    @Test
    void configFormAndHelpFollowTheLocale(JenkinsRule r) throws Exception {
        FreeStyleProject p = allTypes(r);
        String configure = "job/" + p.getName() + "/configure";
        Locale original = Locale.getDefault();
        try {
            List<String> urls;
            Locale.setDefault(Locale.ENGLISH);
            try (JenkinsRule.WebClient en = client(r)) {
                String xml = en.goTo(configure).asXml();
                for (String title : EN_TITLES) {
                    assertTrue(xml.contains(title), "English field title: " + title);
                }
                urls = pluginHelpUrls(en.goTo(configure));
                System.out.println("LocalizationTest: " + urls.size() + " distinct plugin help URLs on the configure page: " + urls);
                assertTrue(urls.size() >= 20, "help buttons for the parameter and source fields, found " + urls.size());
                assertHelpLanguage(r, en, urls, false);
            }

            Locale.setDefault(Locale.SIMPLIFIED_CHINESE);
            try (JenkinsRule.WebClient zh = client(r)) {
                String xml = zh.goTo(configure).asXml();
                for (String title : ZH_TITLES) {
                    assertTrue(xml.contains(title), "zh_CN field title: " + title);
                }
                for (String title : List.of("Minimum Selected", "Select Mode", "Cache TTL (seconds)")) {
                    assertFalse(xml.contains(title), "untranslated English title on the zh_CN page: " + title);
                }
                List<String> zhUrls = pluginHelpUrls(zh.goTo(configure));
                assertEquals(urls.size(), zhUrls.size(), "the same number of help buttons on the zh_CN page: " + zhUrls);
                assertHelpLanguage(r, zh, zhUrls, true);

                // Build page widget texts come from index_zh_CN.properties.
                HtmlElement filter = zh.goTo("job/" + p.getName() + "/build")
                        .getFirstByXPath("//input[contains(@class,'smart-select-filter')]");
                assertNotNull(filter, "filter input rendered");
                assertEquals("输入过滤…", filter.getAttribute("placeholder"));
            }
        } finally {
            Locale.setDefault(original);
        }
    }
}

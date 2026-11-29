package br.com.urbana.connect.application.minorsconsent;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Default-off internal credential and private locator settings. The page path
 * is relative; {@code page-base-url} is optional and only used to build the
 * absolute link returned to the conversation layer.
 */
@ConfigurationProperties(prefix = "urbana.minors-consent")
public class MinorConsentProperties {
    private String internalToken = "";
    private Duration tokenTtl = Duration.ofHours(72);
    private String pageBaseUrl = "";
    private String termsVersion = "2026-11-29-mvp-draft";
    private String termsResource = "consent/minor-consent-term.txt";
    private String codeSecret = "local-mvp-only";

    public String getInternalToken() {
        return internalToken;
    }

    public void setInternalToken(String internalToken) {
        this.internalToken = internalToken == null ? "" : internalToken.trim();
    }

    public Duration getTokenTtl() {
        return tokenTtl;
    }

    public void setTokenTtl(Duration tokenTtl) {
        this.tokenTtl = tokenTtl;
    }

    public String getPageBaseUrl() {
        return pageBaseUrl;
    }

    public void setPageBaseUrl(String pageBaseUrl) {
        this.pageBaseUrl = pageBaseUrl == null ? "" : pageBaseUrl.trim();
    }

    public String getTermsVersion() {
        return termsVersion;
    }

    public void setTermsVersion(String termsVersion) {
        this.termsVersion = termsVersion == null ? "" : termsVersion.trim();
    }

    public String getCodeSecret() {
        return codeSecret;
    }

    public void setCodeSecret(String codeSecret) {
        this.codeSecret = codeSecret == null ? "local-mvp-only" : codeSecret.trim();
    }

    public String getTermsResource() {
        return termsResource;
    }

    public void setTermsResource(String termsResource) {
        this.termsResource = termsResource == null ? "" : termsResource.trim();
    }

    public String pagePath(String token) {
        return "/consentimento-menores/" + token;
    }

    public String pageUrl(String token) {
        String path = pagePath(token);
        if (pageBaseUrl.isBlank()) {
            return path;
        }
        return (pageBaseUrl.endsWith("/")
                ? pageBaseUrl.substring(0, pageBaseUrl.length() - 1) : pageBaseUrl) + path;
    }
}

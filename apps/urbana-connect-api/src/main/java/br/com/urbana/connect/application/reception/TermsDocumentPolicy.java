package br.com.urbana.connect.application.reception;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Technical boundary for terms documents served by this application.
 *
 * <p>The local {@code 2026-12-01} PDFs are editorial drafts ("Minuta para
 * conferência no MVP"), not approved contracts. They must never be presented
 * as definitive terms or accepted for payment while the responsible approval
 * (see {@code docs/termos-adesao/README.md}) is pending. New local PDFs stay
 * blocked until explicitly allowlisted as approved documents.</p>
 */
public final class TermsDocumentPolicy {
    static final String EDITORIAL_MINUTA_VERSION = "2026-12-01";
    private static final Set<String> EDITORIAL_MINUTA_VERSIONS = Set.of(EDITORIAL_MINUTA_VERSION);
    /** Explicit allowlist of approved local PDFs; intentionally empty while #114 approval is pending. */
    private static final Set<String> APPROVED_LOCAL_DOCUMENTS = Set.of();
    private static final Pattern LOCAL_TERMS_PDF = Pattern.compile(
            "(?:^|/)termos/([^/?#]+\\.pdf)(?:[?#].*)?$");
    private static final Pattern DATED_PDF_VERSION = Pattern.compile(
            "-([0-9]{4}-[0-9]{2}-[0-9]{2})\\.pdf$");

    private TermsDocumentPolicy() {
    }

    public static boolean isLocalDocument(String resource) {
        return resource != null && LOCAL_TERMS_PDF.matcher(resource.trim()).find();
    }

    public static String version(String resource) {
        if (!isLocalDocument(resource)) {
            return null;
        }
        Matcher matcher = DATED_PDF_VERSION.matcher(filename(resource));
        return matcher.find() ? matcher.group(1) : null;
    }

    public static boolean isEditorialMinuta(String resource) {
        return isLocalDocument(resource) && EDITORIAL_MINUTA_VERSIONS.contains(version(resource));
    }

    public static boolean isDefinitive(String resource) {
        if (resource == null || resource.isBlank()) {
            return false;
        }
        if (!isLocalDocument(resource)) {
            return true;
        }
        return APPROVED_LOCAL_DOCUMENTS.contains(filename(resource))
                && !EDITORIAL_MINUTA_VERSIONS.contains(version(resource));
    }

    public static void requireDefinitive(String resource) {
        if (!isDefinitive(resource)) {
            throw new TermsApprovalPendingException(
                    isEditorialMinuta(resource)
                            ? "editorial minuta cannot be accepted as a definitive contract"
                            : "terms document is not approved as a definitive contract");
        }
    }

    public static boolean matchesRecordedVersion(String resource, String recordedVersion) {
        String expected = version(resource);
        return expected == null || expected.equals(recordedVersion);
    }

    public static void requireRecordedVersion(String resource, String recordedVersion) {
        if (!matchesRecordedVersion(resource, recordedVersion)) {
            throw new IllegalStateException("terms version does not match the displayed document");
        }
    }

    private static String filename(String resource) {
        Matcher matcher = LOCAL_TERMS_PDF.matcher(resource.trim());
        if (!matcher.find()) {
            throw new IllegalArgumentException("resource is not a local terms document");
        }
        return matcher.group(1);
    }
}

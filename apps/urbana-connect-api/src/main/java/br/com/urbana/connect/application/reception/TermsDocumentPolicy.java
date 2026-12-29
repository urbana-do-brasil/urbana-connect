package br.com.urbana.connect.application.reception;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Explicit approval boundary for definitive terms documents.
 *
 * <p>No document is treated as definitive by URL shape, filename or catalog
 * presence alone. Each service needs an explicitly configured approved
 * resource and version. The operational default is an empty allowlist, so new
 * acceptances stay blocked until the responsible people approve the final
 * document. Test-only fixtures must provide their own approvals in test code.</p>
 */
public final class TermsDocumentPolicy {
    public static final String EDITORIAL_MINUTA_VERSION = "2026-12-01";
    private static final Set<String> EDITORIAL_MINUTA_VERSIONS = Set.of(EDITORIAL_MINUTA_VERSION);
    private static final Pattern LOCAL_TERMS_PDF = Pattern.compile(
            "(?:^|/)termos/([^/?#]+\\.pdf)(?:[?#].*)?$");
    private static final Pattern DATED_PDF_VERSION = Pattern.compile(
            "-([0-9]{4}-[0-9]{2}-[0-9]{2})\\.pdf$");

    private final Map<String, ApprovedDocument> approvedByService;

    private TermsDocumentPolicy(Map<String, ApprovedDocument> approvedByService) {
        this.approvedByService = Collections.unmodifiableMap(new LinkedHashMap<>(approvedByService));
    }

    public static TermsDocumentPolicy empty() {
        return new TermsDocumentPolicy(Map.of());
    }

    public static TermsDocumentPolicy of(Collection<ApprovedDocument> documents) {
        if (documents == null) {
            throw new IllegalArgumentException("approved terms documents must not be null");
        }
        Map<String, ApprovedDocument> values = new LinkedHashMap<>();
        for (ApprovedDocument document : documents) {
            if (document == null) {
                throw new IllegalArgumentException("approved terms document must not be null");
            }
            String service = canonicalService(document.serviceType());
            if (values.putIfAbsent(service, document) != null) {
                throw new IllegalArgumentException("duplicate approved terms document for service: " + service);
            }
            if (isEditorialMinuta(document.resource())) {
                throw new IllegalArgumentException(
                        "editorial minuta cannot be configured as an approved definitive document");
            }
        }
        return new TermsDocumentPolicy(values);
    }

    public record ApprovedDocument(String serviceType, String resource, String version) {
        public ApprovedDocument {
            serviceType = requireText(serviceType, "serviceType");
            resource = requireText(resource, "resource");
            version = requireText(version, "version");
        }
    }

    public Optional<ApprovedDocument> approvedFor(String serviceType) {
        return Optional.ofNullable(approvedByService.get(canonicalService(serviceType)));
    }

    public boolean isDefinitive(String serviceType, String resource, String version) {
        if (resource == null || resource.isBlank() || version == null || version.isBlank()
                || isEditorialMinuta(resource)) {
            return false;
        }
        String service;
        try {
            service = canonicalService(serviceType);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        ApprovedDocument approved = approvedByService.get(service);
        return approved != null
                && approved.resource().equals(resource)
                && approved.version().equals(version);
    }

    public ApprovedDocument requireDefinitive(String serviceType, String resource, String version) {
        ApprovedDocument approved = requireApprovedDocument(serviceType, resource);
        if (version == null || !approved.version().equals(version)) {
            throw new TermsApprovalPendingException(
                    "terms version is not explicitly approved for service " + canonicalService(serviceType));
        }
        return approved;
    }

    public String requireApprovedVersion(String serviceType, String resource) {
        return requireApprovedDocument(serviceType, resource).version();
    }

    private ApprovedDocument requireApprovedDocument(String serviceType, String resource) {
        if (isEditorialMinuta(resource)) {
            throw new TermsApprovalPendingException(
                    "editorial minuta cannot be accepted as a definitive contract");
        }
        String service = canonicalService(serviceType);
        ApprovedDocument approved = approvedByService.get(service);
        if (approved == null || resource == null || !approved.resource().equals(resource)) {
            throw new TermsApprovalPendingException(
                    "terms document is not explicitly approved for service " + service);
        }
        return approved;
    }

    public static boolean isLocalDocument(String resource) {
        return resource != null && LOCAL_TERMS_PDF.matcher(resource.trim()).find();
    }

    /** Extracts the date only for identifying the known local editorial drafts. */
    public static String version(String resource) {
        if (!isLocalDocument(resource)) {
            return null;
        }
        Matcher matcher = DATED_PDF_VERSION.matcher(filename(resource));
        return matcher.find() ? matcher.group(1) : null;
    }

    public static boolean isEditorialMinuta(String resource) {
        String version = version(resource);
        return version != null && EDITORIAL_MINUTA_VERSIONS.contains(version);
    }

    public static String canonicalService(String serviceType) {
        if (serviceType == null || serviceType.isBlank()) {
            throw new IllegalArgumentException("serviceType must not be blank");
        }
        String normalized = serviceType.trim().toUpperCase(Locale.ROOT)
                .replace('-', '_').replace(' ', '_');
        return "DECOR".equals(normalized) ? "DECOR_INTERIORES" : normalized;
    }

    private static String filename(String resource) {
        Matcher matcher = LOCAL_TERMS_PDF.matcher(resource.trim());
        if (!matcher.find()) {
            throw new IllegalArgumentException("resource is not a local terms document");
        }
        return matcher.group(1);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}

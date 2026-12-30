package br.com.urbana.connect.application.reception;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Explicit operational approvals for definitive terms. Empty by default; no
 * local draft, catalog fixture or external document is approved automatically.
 */
@ConfigurationProperties(prefix = "urbana.terms")
public class TermsProperties {
    private List<Document> approved = new ArrayList<>();

    public List<Document> getApproved() {
        return approved;
    }

    public void setApproved(List<Document> approved) {
        this.approved = approved == null ? new ArrayList<>() : new ArrayList<>(approved);
    }

    public List<TermsDocumentPolicy.ApprovedDocument> approvedDocuments() {
        if (approved == null) {
            return List.of();
        }
        return approved.stream()
                .map(document -> {
                    if (document == null) {
                        throw new IllegalArgumentException("approved terms document must not be null");
                    }
                    return new TermsDocumentPolicy.ApprovedDocument(
                            document.getServiceType(), document.getResource(), document.getVersion());
                })
                .toList();
    }

    public static class Document {
        private String serviceType;
        private String resource;
        private String version;

        public String getServiceType() {
            return serviceType;
        }

        public void setServiceType(String serviceType) {
            this.serviceType = serviceType;
        }

        public String getResource() {
            return resource;
        }

        public void setResource(String resource) {
            this.resource = resource;
        }

        public String getVersion() {
            return version;
        }

        public void setVersion(String version) {
            this.version = version;
        }
    }
}

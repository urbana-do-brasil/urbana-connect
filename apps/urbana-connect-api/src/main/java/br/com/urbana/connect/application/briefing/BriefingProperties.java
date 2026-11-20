package br.com.urbana.connect.application.briefing;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * T04 is safe by default: no storage, no architect identity, and therefore no
 * production principal is guessed. The local simulation is an explicit flag.
 */
@ConfigurationProperties(prefix = "urbana.briefing")
public class BriefingProperties {
    private String storageDir = "";
    private Duration challengeTtl = Duration.ofMinutes(10);
    private Duration sessionTtl = Duration.ofDays(7);
    private int maxAttempts = 5;
    private boolean cookieSecure;
    private String defaultArchitectId = "";
    private long maxPhotoBytes = 8L * 1024 * 1024;
    private long maxVideoBytes = 50L * 1024 * 1024;
    private String reviewBaseUrl = "http://localhost:4173";
    private ReviewNotifications reviewNotifications = new ReviewNotifications();
    private CorrectionNotifications correctionNotifications = new CorrectionNotifications();
    private Architect architect = new Architect();

    public String getStorageDir() {
        return storageDir;
    }

    public void setStorageDir(String storageDir) {
        this.storageDir = storageDir;
    }

    public Duration getChallengeTtl() {
        return challengeTtl;
    }

    public void setChallengeTtl(Duration challengeTtl) {
        this.challengeTtl = challengeTtl;
    }

    public Duration getSessionTtl() {
        return sessionTtl;
    }

    public void setSessionTtl(Duration sessionTtl) {
        this.sessionTtl = sessionTtl;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public boolean isCookieSecure() {
        return cookieSecure;
    }

    public void setCookieSecure(boolean cookieSecure) {
        this.cookieSecure = cookieSecure;
    }

    public String getDefaultArchitectId() {
        return defaultArchitectId;
    }

    public void setDefaultArchitectId(String defaultArchitectId) {
        this.defaultArchitectId = defaultArchitectId;
    }

    public long getMaxPhotoBytes() {
        return maxPhotoBytes;
    }

    public void setMaxPhotoBytes(long maxPhotoBytes) {
        this.maxPhotoBytes = maxPhotoBytes;
    }

    public long getMaxVideoBytes() {
        return maxVideoBytes;
    }

    public void setMaxVideoBytes(long maxVideoBytes) {
        this.maxVideoBytes = maxVideoBytes;
    }

    public String getReviewBaseUrl() {
        return reviewBaseUrl;
    }

    public void setReviewBaseUrl(String reviewBaseUrl) {
        this.reviewBaseUrl = reviewBaseUrl;
    }

    public ReviewNotifications getReviewNotifications() {
        return reviewNotifications;
    }

    public void setReviewNotifications(ReviewNotifications reviewNotifications) {
        this.reviewNotifications = reviewNotifications == null
                ? new ReviewNotifications() : reviewNotifications;
    }

    public CorrectionNotifications getCorrectionNotifications() {
        return correctionNotifications;
    }

    public void setCorrectionNotifications(CorrectionNotifications correctionNotifications) {
        this.correctionNotifications = correctionNotifications == null
                ? new CorrectionNotifications() : correctionNotifications;
    }

    public Architect getArchitect() {
        return architect;
    }

    public void setArchitect(Architect architect) {
        this.architect = architect;
    }

    /** Internal e-mail notice for one explicit briefing submission. */
    public static class ReviewNotifications {
        private boolean enabled;
        private String recipient = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getRecipient() {
            return recipient;
        }

        public void setRecipient(String recipient) {
            this.recipient = recipient == null ? "" : recipient;
        }
    }

    /**
     * Customer correction notice is disabled by default. The only implemented
     * mode records the notice locally for demonstration; no WhatsApp or paid
     * template is called by this slice.
     */
    public static class CorrectionNotifications {
        private String mode = "disabled";

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode == null ? "disabled" : mode;
        }
    }

    public static class Architect {
        private String mode = "deny";
        private List<Principal> principals = new ArrayList<>();

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public List<Principal> getPrincipals() {
            return principals;
        }

        public void setPrincipals(List<Principal> principals) {
            this.principals = principals == null ? new ArrayList<>() : principals;
        }
    }

    public static class Principal {
        private String id = "";
        private String token = "";

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }
    }
}

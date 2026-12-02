package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.application.payment.BriefingPageService;
import br.com.urbana.connect.domain.briefing.model.BriefingAccessChallenge;
import br.com.urbana.connect.domain.briefing.model.BriefingAccessSession;
import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAccessGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import org.springframework.dao.DuplicateKeyException;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Locator, browser-bound challenge, and WhatsApp-proof verification. The
 * payment link is only a locator; no content is returned before the browser
 * session is bound to the contracting contact's real WhatsApp address.
 *
 * <p>Token resolution is delegated to the shared #71
 * {@link BriefingPageService#access(String)} boundary so single-unit and
 * joint-charge item links use the same paid/unit projection.</p>
 */
public final class BriefingAccessService {
    private static final Pattern CODE_PATTERN = Pattern.compile(
            "^BRF-([A-Z2-9]{6})-([A-Z2-9]{6})$");
    private static final int MAX_CREATE_ATTEMPTS = 3;

    private final BriefingPageService locator;
    private final BriefingAccessGateway sessions;
    private final BriefingRetentionGateway retentions;
    private final Optional<ChannelAddressGateway> addresses;
    private final BriefingProperties properties;
    private final Clock clock;
    private final boolean simulatorEnabled;

    public BriefingAccessService(BriefingPageService locator, BriefingAccessGateway sessions,
                                 BriefingRetentionGateway retentions,
                                 Optional<ChannelAddressGateway> addresses, BriefingProperties properties,
                                 Clock clock) {
        this(locator, sessions, retentions, addresses, properties, clock, false);
    }

    public BriefingAccessService(BriefingPageService locator, BriefingAccessGateway sessions,
                                 BriefingRetentionGateway retentions,
                                 Optional<ChannelAddressGateway> addresses, BriefingProperties properties,
                                 Clock clock, boolean simulatorEnabled) {
        this.locator = Objects.requireNonNull(locator, "locator");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.retentions = Objects.requireNonNull(retentions, "retentions");
        this.addresses = Objects.requireNonNull(addresses, "addresses");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.simulatorEnabled = simulatorEnabled;
    }

    public PageView pageView(String token) {
        BriefingPageService.BriefingAccess access = locator.access(token);
        if (!access.found() || contentDisposed(access)) {
            return new PageView(PageState.NOT_FOUND, access);
        }
        if (access.released()) {
            return new PageView(PageState.RELEASED, access);
        }
        return new PageView(access.reviewPending() ? PageState.REVIEW_PENDING : PageState.LOCKED, access);
    }

    public BriefingPageService.BriefingAccess requireReleased(String token) {
        BriefingPageService.BriefingAccess access = locator.access(token);
        if (!access.found() || contentDisposed(access)) {
            throw BriefingException.notFound();
        }
        if (!access.released()) {
            throw BriefingException.paymentNotReleased();
        }
        return access;
    }

    public VerificationTicket issueChallenge(String token, String browserCookie) {
        BriefingPageService.BriefingAccess access = requireReleased(token);
        String browserHash = browserHash(browserCookie);
        boolean simulator = isSimulatorContact(access.contactId());
        String destination = simulator ? "a conversa local da contratação"
                : addresses.flatMap(gateway -> gateway.findAddress(access.contactId()))
                        .filter(value -> !value.isBlank())
                        .map(BriefingAccessService::maskedPhone)
                        .orElseThrow(BriefingException::verificationUnavailable);
        Instant now = clock.instant();
        sessions.revokePendingChallenges(access.chargeId(), browserHash, now);
        for (int attempt = 0; attempt < MAX_CREATE_ATTEMPTS; attempt++) {
            String publicRef = BriefingSecrets.randomRef(6);
            String secret = BriefingSecrets.randomRef(6);
            BriefingAccessChallenge challenge = BriefingAccessChallenge.create(UUID.randomUUID().toString(),
                    access.chargeId(), access.contactId(), browserHash, publicRef,
                    BriefingSecrets.sha256(secret), properties.getMaxAttempts(), now,
                    now.plus(properties.getChallengeTtl()));
            try {
                sessions.createChallenge(challenge);
                return new VerificationTicket("BRF-" + publicRef + "-" + secret, destination,
                        challenge.expiresAt(), simulator);
            } catch (DuplicateKeyException collision) {
                // Regenerate a fresh public reference without exposing any state.
            }
        }
        throw BriefingException.verificationUnavailable();
    }

    public BriefingPageService.BriefingAccess requireSession(String token, String browserCookie) {
        BriefingPageService.BriefingAccess access = requireReleased(token);
        String browserHash = browserHash(browserCookie);
        BriefingAccessSession session = sessions.findSession(access.chargeId(), browserHash)
                .orElseThrow(BriefingException::accessRequired);
        if (!session.active(clock.instant())
                || !session.contactId().equals(access.contactId())
                || !session.chargeId().equals(access.chargeId())) {
            throw BriefingException.accessRequired();
        }
        return access;
    }

    public boolean hasSession(String token, String browserCookie) {
        try {
            requireSession(token, browserCookie);
            return true;
        } catch (BriefingException failure) {
            if (failure.code() == BriefingException.Code.ACCESS_REQUIRED) {
                return false;
            }
            throw failure;
        }
    }

    /**
     * Consumes a BRF-prefixed WhatsApp message before it can reach any AI or
     * conversation path. Returns false only for messages that are not
     * verification attempts at all.
     */
    public boolean verifyWhatsAppMessage(String phoneNumber, String text) {
        return verifyMessage(text, contactId -> !isSimulatorContact(contactId)
                && addresses.flatMap(gateway -> gateway.findAddress(contactId))
                        .filter(expected -> samePhone(expected, phoneNumber)).isPresent());
    }

    public boolean verifySimulatorMessage(String contactId, String text) {
        return isSimulatorContact(contactId) && verifyMessage(text, contactId::equals);
    }

    private boolean isSimulatorContact(String contactId) {
        return simulatorEnabled && contactId.startsWith("poc:");
    }

    private boolean verifyMessage(String text, Predicate<String> sameSender) {
        if (text == null) {
            return false;
        }
        String normalized = text.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
        if (!normalized.startsWith("BRF-")) {
            return false;
        }
        Matcher matcher = CODE_PATTERN.matcher(normalized);
        if (!matcher.matches()) {
            return true;
        }
        Optional<BriefingAccessChallenge> found = sessions.findChallengeByPublicRef(matcher.group(1));
        if (found.isEmpty()) {
            return true;
        }
        BriefingAccessChallenge challenge = found.orElseThrow();
        if (!sameSender.test(challenge.contactId())) {
            return true;
        }
        Instant now = clock.instant();
        if (challenge.status() != br.com.urbana.connect.domain.briefing.model.BriefingAccessChallengeStatus.PENDING
                || !challenge.active(now)) {
            if (challenge.active(now) || challenge.status()
                    == br.com.urbana.connect.domain.briefing.model.BriefingAccessChallengeStatus.PENDING) {
                sessions.saveChallenge(challenge.revoke(now));
            }
            return true;
        }
        boolean sameSecret = BriefingSecrets.constantTimeEquals(challenge.codeHash(),
                BriefingSecrets.sha256(matcher.group(2)));
        if (!sameSecret) {
            sessions.saveChallenge(challenge.recordAttempt(now));
            return true;
        }
        sessions.saveChallenge(challenge.verify(now));
        sessions.saveSession(new BriefingAccessSession(sessionId(challenge.chargeId(), challenge.browserHash()),
                challenge.chargeId(), challenge.contactId(), challenge.browserHash(), now,
                now.plus(properties.getSessionTtl()), null));
        return true;
    }

    public String newBrowserToken() {
        return BriefingSecrets.randomBrowserToken();
    }

    public String browserHash(String browserCookie) {
        if (browserCookie == null || browserCookie.isBlank() || browserCookie.length() > 256) {
            throw BriefingException.accessRequired();
        }
        return BriefingSecrets.sha256(browserCookie);
    }

    private static String sessionId(String chargeId, String browserHash) {
        return "access:" + chargeId + ":" + browserHash;
    }

    private boolean contentDisposed(BriefingPageService.BriefingAccess access) {
        return access.contractingUnitId() != null
                && retentions.findByContractingUnitId(access.contractingUnitId())
                .filter(BriefingRetention::blocksContentAccess)
                .isPresent();
    }

    private static boolean samePhone(String expected, String presented) {
        String left = digits(expected);
        String right = digits(presented);
        return !left.isBlank() && left.equals(right);
    }

    private static String digits(String value) {
        return value == null ? "" : value.replaceAll("\\D", "");
    }

    private static String maskedPhone(String phone) {
        String digits = digits(phone);
        if (digits.length() < 4) {
            return "seu WhatsApp";
        }
        return "•••• " + digits.substring(digits.length() - 4);
    }

    public enum PageState {
        NOT_FOUND,
        LOCKED,
        REVIEW_PENDING,
        RELEASED
    }

    public record PageView(PageState state, BriefingPageService.BriefingAccess access) {
    }

    public record VerificationTicket(String code, String maskedPhone, Instant expiresAt, boolean simulator) {
    }
}

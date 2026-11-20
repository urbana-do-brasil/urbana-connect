package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingAccessChallenge;
import br.com.urbana.connect.domain.briefing.model.BriefingAccessSession;
import br.com.urbana.connect.domain.briefing.model.BriefingCharge;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAccessGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingChargeGateway;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import org.springframework.dao.DuplicateKeyException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Locator, browser-bound challenge, and WhatsApp-proof verification. The
 * payment link is only a locator; no content is returned before the browser
 * session is bound to the contracting contact's real WhatsApp address.
 */
public final class BriefingAccessService {
    private static final int MAX_TOKEN_LENGTH = 256;
    private static final Pattern CODE_PATTERN = Pattern.compile(
            "^BRF-([A-Z2-9]{6})-([A-Z2-9]{6})$");
    private static final int MAX_CREATE_ATTEMPTS = 3;

    private final BriefingChargeGateway charges;
    private final BriefingAccessGateway access;
    private final Optional<ChannelAddressGateway> addresses;
    private final BriefingProperties properties;
    private final Clock clock;

    public BriefingAccessService(BriefingChargeGateway charges, BriefingAccessGateway access,
                                 Optional<ChannelAddressGateway> addresses, BriefingProperties properties,
                                 Clock clock) {
        this.charges = Objects.requireNonNull(charges, "charges");
        this.access = Objects.requireNonNull(access, "access");
        this.addresses = addresses == null ? Optional.empty() : addresses;
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public PageView pageView(String token) {
        Optional<BriefingCharge> found = findByToken(token);
        if (found.isEmpty()) {
            return new PageView(PageState.NOT_FOUND, null);
        }
        BriefingCharge charge = found.orElseThrow();
        if (charge.releaseStatus() == br.com.urbana.connect.domain.briefing.model.BriefingReleaseStatus.RELEASED) {
            return new PageView(PageState.RELEASED, charge);
        }
        return new PageView(charge.reviewPending() ? PageState.REVIEW_PENDING : PageState.LOCKED, charge);
    }

    public BriefingCharge requireReleased(String token) {
        BriefingCharge charge = findByToken(token)
                .orElseThrow(BriefingException::notFound);
        if (!charge.released()) {
            throw BriefingException.paymentNotReleased();
        }
        return charge;
    }

    public VerificationTicket issueChallenge(String token, String browserCookie) {
        BriefingCharge charge = requireReleased(token);
        String browserHash = browserHash(browserCookie);
        String phone = addresses.flatMap(gateway -> gateway.findAddress(charge.contactId()))
                .filter(value -> !value.isBlank())
                .orElseThrow(BriefingException::verificationUnavailable);
        Instant now = clock.instant();
        access.revokePendingChallenges(charge.chargeId(), browserHash, now);
        for (int attempt = 0; attempt < MAX_CREATE_ATTEMPTS; attempt++) {
            String publicRef = BriefingSecrets.randomRef(6);
            String secret = BriefingSecrets.randomRef(6);
            BriefingAccessChallenge challenge = BriefingAccessChallenge.create(UUID.randomUUID().toString(),
                    charge.chargeId(), charge.contactId(), browserHash, publicRef,
                    BriefingSecrets.sha256(secret), properties.getMaxAttempts(), now,
                    now.plus(properties.getChallengeTtl()));
            try {
                access.createChallenge(challenge);
                return new VerificationTicket("BRF-" + publicRef + "-" + secret, maskedPhone(phone),
                        challenge.expiresAt());
            } catch (DuplicateKeyException collision) {
                // Regenerate a fresh public reference without exposing any state.
            }
        }
        throw BriefingException.verificationUnavailable();
    }

    public BriefingCharge requireSession(String token, String browserCookie) {
        BriefingCharge charge = requireReleased(token);
        String browserHash = browserHash(browserCookie);
        BriefingAccessSession session = access.findSession(charge.chargeId(), browserHash)
                .orElseThrow(BriefingException::accessRequired);
        if (!session.active(clock.instant())
                || !session.contactId().equals(charge.contactId())
                || !session.chargeId().equals(charge.chargeId())) {
            throw BriefingException.accessRequired();
        }
        return charge;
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
        Optional<BriefingAccessChallenge> found = access.findChallengeByPublicRef(matcher.group(1));
        if (found.isEmpty()) {
            return true;
        }
        BriefingAccessChallenge challenge = found.orElseThrow();
        Instant now = clock.instant();
        if (challenge.status() != br.com.urbana.connect.domain.briefing.model.BriefingAccessChallengeStatus.PENDING
                || !challenge.active(now)) {
            if (challenge.active(now) || challenge.status()
                    == br.com.urbana.connect.domain.briefing.model.BriefingAccessChallengeStatus.PENDING) {
                access.saveChallenge(challenge.revoke(now));
            }
            return true;
        }
        BriefingCharge charge = charges.findByChargeId(challenge.chargeId()).orElse(null);
        if (charge == null || !charge.released()) {
            access.saveChallenge(challenge.revoke(now));
            return true;
        }
        String expectedPhone = addresses.flatMap(gateway -> gateway.findAddress(charge.contactId()))
                .orElse(null);
        boolean samePhone = expectedPhone != null && samePhone(expectedPhone, phoneNumber);
        boolean sameSecret = BriefingSecrets.constantTimeEquals(challenge.codeHash(),
                BriefingSecrets.sha256(matcher.group(2)));
        if (!samePhone || !sameSecret) {
            access.saveChallenge(challenge.recordAttempt(now));
            return true;
        }
        access.saveChallenge(challenge.verify(now));
        access.saveSession(new BriefingAccessSession(sessionId(charge.chargeId(), challenge.browserHash()),
                charge.chargeId(), charge.contactId(), challenge.browserHash(), now,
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

    private Optional<BriefingCharge> findByToken(String token) {
        if (token == null || token.isBlank() || token.length() > MAX_TOKEN_LENGTH) {
            return Optional.empty();
        }
        return charges.findByTokenHash(BriefingSecrets.sha256(token));
    }

    private static String sessionId(String chargeId, String browserHash) {
        return "access:" + chargeId + ":" + browserHash;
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

    public record PageView(PageState state, BriefingCharge charge) {
    }

    public record VerificationTicket(String code, String maskedPhone, Instant expiresAt) {
    }
}

package br.com.urbana.connect.application.operator.identity;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.annotation.Id;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@ConditionalOnProperty(name = "operator.identity.enabled", havingValue = "true")
public class OperatorIdentity {
    static final String ACCOUNTS = "operator_accounts";
    static final String SESSIONS = "operator_sessions";
    static final String LOGIN_LIMITS = "operator_login_limits";
    private static final Duration IDLE_LIMIT = Duration.ofMinutes(30);
    private static final Duration ABSOLUTE_LIMIT = Duration.ofHours(12);
    private static final long LIMIT_WINDOW_SECONDS = Duration.ofMinutes(15).toSeconds();
    private static final int MAX_ATTEMPTS = 5;
    private static final Pattern EMAIL = Pattern.compile("[^\\s@]+@[^\\s@]+");
    private static final Pattern SESSION_TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Logger AUDIT = LoggerFactory.getLogger(OperatorIdentity.class);
    private final MongoTemplate mongo;
    private final Clock clock;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(12);
    private final SecureRandom random = new SecureRandom();
    private final String dummyHash;

    public OperatorIdentity(MongoTemplate mongo, ObjectProvider<Clock> clocks) {
        this.mongo = mongo;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        this.dummyHash = passwords.encode(newToken());
        mongo.indexOps(ACCOUNTS).ensureIndex(new Index().on("email", Sort.Direction.ASC).unique());
        mongo.indexOps(ACCOUNTS).ensureIndex(new Index().on("role", Sort.Direction.ASC).unique()
                .partial(PartialIndexFilter.of(new Document("role", "CEO"))));
        for (String collection : new String[]{SESSIONS, LOGIN_LIMITS}) {
            mongo.indexOps(collection).ensureIndex(new Index().on("expiresAt", Sort.Direction.ASC)
                    .expire(Duration.ZERO));
        }
    }

    public void bootstrapCeo(String email, String name, String password) {
        String normalized = normalizeEmail(email);
        if (normalized == null || name == null || name.isBlank() || name.length() > 160
                || !validPassword(password) || password.length() < 12) {
            throw new IllegalStateException("Invalid operator CEO bootstrap configuration");
        }
        Account existing = findCeo();
        if (existing == null) {
            Account initial = new Account(UUID.randomUUID().toString(), name.trim(), normalized,
                    "CEO", true, passwords.encode(password));
            try {
                mongo.insert(initial, ACCOUNTS);
                audit("bootstrap", initial.id(), "created");
                return;
            } catch (DuplicateKeyException concurrentBootstrap) {
                existing = findCeo();
            }
        }
        if (existing == null || !existing.email().equals(normalized)) {
            throw new IllegalStateException("Operator CEO bootstrap conflicts with an existing account");
        }
        audit("bootstrap", existing.id(), "already_initialized");
    }

    public Login login(String email, String password) {
        String normalized = normalizeEmail(email);
        Instant now = clock.instant();
        if (!consumeAttempt(normalized, now)) {
            audit("login", null, "limited");
            return new Login(Limit.RATE_LIMITED, null, null);
        }

        Account account = normalized == null ? null
                : mongo.findOne(Query.query(Criteria.where("email").is(normalized)), Account.class, ACCOUNTS);
        boolean active = account != null && account.active();
        boolean passwordValid = validPassword(password);
        boolean matches = passwords.matches(passwordValid ? password : "", active ? account.passwordHash() : dummyHash);
        if (!active || !passwordValid || !matches) {
            audit("login", account == null ? null : account.id(), "rejected");
            return new Login(Limit.UNAUTHORIZED, null, null);
        }

        String token = newToken();
        mongo.insert(new Session(digest(token), account.id(), now.plus(IDLE_LIMIT),
                now.plus(ABSOLUTE_LIMIT)), SESSIONS);
        audit("login", account.id(), "created");
        return new Login(Limit.OK, token, principal(account));
    }

    public Optional<Principal> current(String token) {
        return resolve(token, false).map(Authorized::principal);
    }

    /**
     * Internal display name lookup for operator-facing read models. Returns
     * only the name so callers never receive e-mail or credential fields.
     */
    public Optional<String> displayName(String operatorId) {
        if (operatorId == null || operatorId.isBlank()) {
            return Optional.empty();
        }
        Query query = Query.query(Criteria.where("_id").is(operatorId));
        query.fields().include("name");
        Document account = mongo.findOne(query, Document.class, ACCOUNTS);
        Object name = account == null ? null : account.get("name");
        return name instanceof String value && !value.isBlank()
                ? Optional.of(value.trim()) : Optional.empty();
    }

    public boolean activity(String token) {
        return resolve(token, true).isPresent();
    }

    public void logout(String token) {
        if (!validToken(token)) {
            return;
        }
        Session removed = mongo.findAndRemove(Query.query(Criteria.where("_id").is(digest(token))),
                Session.class, SESSIONS);
        if (removed != null) {
            audit("logout", removed.accountId(), "revoked");
        }
    }

    private Optional<Authorized> resolve(String token, boolean activity) {
        if (!validToken(token)) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Query live = Query.query(Criteria.where("_id").is(digest(token))
                .and("expiresAt").gt(now).and("absoluteExpiry").gt(now));
        Session session = mongo.findOne(live, Session.class, SESSIONS);
        if (session == null) {
            return Optional.empty();
        }
        Account account = mongo.findById(session.accountId(), Account.class, ACCOUNTS);
        if (account == null || !account.active()) {
            mongo.remove(live, SESSIONS);
            return Optional.empty();
        }
        if (activity) {
            Instant idleExpiry = now.plus(IDLE_LIMIT);
            Instant expiry = idleExpiry.isBefore(session.absoluteExpiry()) ? idleExpiry : session.absoluteExpiry();
            if (mongo.updateFirst(live, new Update().max("expiresAt", expiry), SESSIONS).getMatchedCount() == 0) {
                return Optional.empty();
            }
        }
        return Optional.of(new Authorized(principal(account)));
    }

    private boolean consumeAttempt(String email, Instant now) {
        long window = now.getEpochSecond() / LIMIT_WINDOW_SECONDS;
        Instant end = Instant.ofEpochSecond((window + 1) * LIMIT_WINDOW_SECONDS);
        Query key = Query.query(Criteria.where("_id").is(window + ":" + digest(email == null ? "" : email)));
        Update count = new Update().inc("attempts", 1).setOnInsert("expiresAt", end);
        FindAndModifyOptions options = FindAndModifyOptions.options().returnNew(true).upsert(true);
        LoginCounter counter;
        try {
            counter = mongo.findAndModify(key, count, options, LoginCounter.class, LOGIN_LIMITS);
        } catch (DuplicateKeyException concurrentAttempt) {
            counter = mongo.findAndModify(key, count, options.upsert(false), LoginCounter.class, LOGIN_LIMITS);
        }
        return counter != null && counter.attempts() <= MAX_ATTEMPTS;
    }

    private Account findCeo() {
        return mongo.findOne(Query.query(Criteria.where("role").is("CEO")), Account.class, ACCOUNTS);
    }

    private Principal principal(Account account) {
        return new Principal(account.id(), account.name(), account.email(), account.role());
    }

    private String normalizeEmail(String email) {
        if (email == null || email.length() > 254) {
            return null;
        }
        String normalized = email.strip().toLowerCase(Locale.ROOT);
        return EMAIL.matcher(normalized).matches() ? normalized : null;
    }

    private boolean validPassword(String password) {
        return password != null && password.length() <= 72
                && password.getBytes(StandardCharsets.UTF_8).length <= 72 && !password.isBlank();
    }

    private boolean validToken(String token) {
        return token != null && SESSION_TOKEN.matcher(token).matches();
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    private void audit(String action, String operatorId, String result) {
        AUDIT.info("event=operator_identity at={} action={} operatorId={} result={}",
                clock.instant(), action, operatorId, result);
    }

    public enum Limit { OK, UNAUTHORIZED, RATE_LIMITED }
    public record Login(Limit result, String token, Principal principal) {}
    public record Principal(String id, String name, String email, String role) {}
    private record Authorized(Principal principal) {}
    private record Account(@Id String id, String name, String email, String role, boolean active,
                           String passwordHash) {}
    private record Session(@Id String id, String accountId, Instant expiresAt, Instant absoluteExpiry) {}
    private record LoginCounter(@Id String id, long attempts, Instant expiresAt) {}
}

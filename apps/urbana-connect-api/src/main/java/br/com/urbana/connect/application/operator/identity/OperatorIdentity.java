package br.com.urbana.connect.application.operator.identity;

import br.com.urbana.connect.application.operator.OperatorConversationLock;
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
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

@Service
@ConditionalOnProperty(name = "operator.identity.enabled", havingValue = "true")
public class OperatorIdentity {
    static final String ACCOUNTS = "operator_accounts";
    static final String SESSIONS = "operator_sessions";
    static final String LOGIN_LIMITS = "operator_login_limits";
    private static final Duration IDLE_LIMIT = Duration.ofMinutes(30);
    private static final Duration ABSOLUTE_LIMIT = Duration.ofHours(12);
    private static final Duration ACCESS_CODE_TTL = Duration.ofMinutes(30);
    private static final long LIMIT_WINDOW_SECONDS = Duration.ofMinutes(15).toSeconds();
    private static final int MAX_ATTEMPTS = 5;
    private static final int MIN_PASSWORD_BYTES = 12;
    private static final Pattern EMAIL = Pattern.compile("[^\\s@]+@[^\\s@]+");
    private static final Pattern SESSION_TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Logger AUDIT = LoggerFactory.getLogger(OperatorIdentity.class);
    private final MongoTemplate mongo;
    private final Clock clock;
    private final OperatorConversationLock accountLocks;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(12);
    private final SecureRandom random = new SecureRandom();
    private final String dummyHash;

    public OperatorIdentity(MongoTemplate mongo, ObjectProvider<Clock> clocks,
                            OperatorConversationLock accountLocks) {
        this.mongo = mongo;
        this.accountLocks = accountLocks;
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
                || !validNewPassword(password)) {
            throw new IllegalStateException("Invalid operator CEO bootstrap configuration");
        }
        Account existing = findCeo();
        if (existing == null) {
            Account initial = new Account(UUID.randomUUID().toString(), name.trim(), normalized,
                    "CEO", true, passwords.encode(password), null, null, 0L);
            try {
                mongo.insert(initial, ACCOUNTS);
                audit("bootstrap", "system", initial.id(), "created");
                return;
            } catch (DuplicateKeyException concurrentBootstrap) {
                existing = findCeo();
            }
        }
        if (existing == null || !existing.email().equals(normalized)) {
            throw new IllegalStateException("Operator CEO bootstrap conflicts with an existing account");
        }
        audit("bootstrap", "system", existing.id(), "already_initialized");
    }

    public Login login(String email, String password) {
        String normalized = normalizeEmail(email);
        Instant now = clock.instant();
        if (!consumeAttempt(normalized == null ? "" : normalized, now)) {
            audit("login", null, null, "limited");
            return new Login(Limit.RATE_LIMITED, null, null);
        }

        Account account = normalized == null ? null
                : mongo.findOne(Query.query(Criteria.where("email").is(normalized)), Account.class, ACCOUNTS);
        boolean active = account != null && account.active();
        boolean hasPassword = account != null && account.passwordHash() != null;
        boolean passwordValid = validPassword(password);
        boolean matches = passwords.matches(passwordValid ? password : "",
                active && hasPassword ? account.passwordHash() : dummyHash);
        if (!active || !hasPassword || !passwordValid || !matches) {
            audit("login", account == null ? null : account.id(),
                    account == null ? null : account.id(), "rejected");
            return new Login(Limit.UNAUTHORIZED, null, null);
        }

        String token = newToken();
        mongo.insert(new Session(digest(token), account.id(), now.plus(IDLE_LIMIT),
                now.plus(ABSOLUTE_LIMIT), credentialVersion(account)), SESSIONS);
        audit("login", account.id(), account.id(), "created");
        return new Login(Limit.OK, token, principal(account));
    }

    public Optional<Principal> current(String token) {
        return resolve(token, false).map(Authorized::principal);
    }

    public <T> T withAccountLifecycle(String accountId, Function<String, T> action) {
        String canonicalId = findAccount(accountId).id();
        try {
            return accountLocks.withLock("operator-account:" + canonicalId, () -> action.apply(canonicalId));
        } catch (OperatorConversationLock.BusyException busy) {
            throw new OperatorAccountException(OperatorAccountException.Code.CONFLICT);
        }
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
            audit("logout", removed.accountId(), removed.accountId(), "revoked");
        }
    }

    public IssuedAccess createAttendant(String actorId, String name, String email) {
        String normalized = normalizeEmail(email);
        String cleanName = name == null ? null : name.strip();
        if (normalized == null || cleanName == null || cleanName.isEmpty() || cleanName.length() > 160) {
            audit("account_create", actorId, null, "invalid");
            throw new OperatorAccountException(OperatorAccountException.Code.INVALID_INPUT);
        }
        String id = UUID.randomUUID().toString();
        String code = newToken();
        Instant now = clock.instant();
        Account account = new Account(id, cleanName, normalized, "ATTENDANT", true,
                null, digest(code), now.plus(ACCESS_CODE_TTL), 0L);
        try {
            mongo.insert(account, ACCOUNTS);
        } catch (DuplicateKeyException duplicate) {
            audit("account_create", actorId, null, "duplicate");
            throw new OperatorAccountException(OperatorAccountException.Code.DUPLICATE_EMAIL);
        }
        audit("account_create", actorId, id, "created");
        return new IssuedAccess(view(account), code);
    }

    public List<AccountView> listAccounts() {
        return mongo.find(Query.query(new Criteria()).with(Sort.by(Sort.Direction.ASC, "email")),
                        Account.class, ACCOUNTS)
                .stream().map(this::view).toList();
    }

    public AccountView account(String id) {
        return view(findAccount(id));
    }

    public IssuedAccess resetAccess(String actorId, String id) {
        Account account = findAccount(id);
        if ("CEO".equals(account.role())) {
            audit("access_reset", actorId, account.id(), "ceo_protected");
            throw new OperatorAccountException(OperatorAccountException.Code.CEO_PROTECTED);
        }
        if (!account.active()) {
            audit("access_reset", actorId, account.id(), "inactive");
            throw new OperatorAccountException(OperatorAccountException.Code.ACCOUNT_INACTIVE);
        }
        Instant now = clock.instant();
        String code = newToken();
        Query query = Query.query(Criteria.where("_id").is(account.id()).and("role").is("ATTENDANT")
                .and("active").is(true).and("credentialVersion").is(account.credentialVersion()));
        Update update = new Update().set("accessCodeHash", digest(code))
                .set("accessCodeExpiresAt", now.plus(ACCESS_CODE_TTL))
                .unset("passwordHash").set("credentialVersion", credentialVersion(account) + 1);
        Account updated = mongo.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), Account.class, ACCOUNTS);
        if (updated == null) {
            Account current = findAccount(id);
            if ("CEO".equals(current.role())) {
                throw new OperatorAccountException(OperatorAccountException.Code.CEO_PROTECTED);
            }
            throw new OperatorAccountException(current.active()
                    ? OperatorAccountException.Code.CONFLICT : OperatorAccountException.Code.ACCOUNT_INACTIVE);
        }
        revokePriorSessions(updated.id(), credentialVersion(updated));
        audit("access_reset", actorId, updated.id(), "issued");
        return new IssuedAccess(view(updated), code);
    }

    public FirstAccessOutcome firstAccess(String email, String code, String password) {
        String normalized = normalizeEmail(email);
        if (normalized == null || code == null || code.isBlank() || code.length() > 256) {
            throw new OperatorAccountException(OperatorAccountException.Code.INVALID_INPUT);
        }
        if (!validNewPassword(password)) {
            throw new OperatorAccountException(OperatorAccountException.Code.INVALID_PASSWORD);
        }
        Instant now = clock.instant();
        if (!consumeAttempt("first-access:" + normalized, now)) {
            audit("first_access", null, null, "limited");
            return FirstAccessOutcome.RATE_LIMITED;
        }
        Account account = mongo.findOne(Query.query(Criteria.where("email").is(normalized)),
                Account.class, ACCOUNTS);
        if (account == null || !account.active() || account.passwordHash() != null
                || account.accessCodeHash() == null || account.accessCodeExpiresAt() == null
                || !account.accessCodeExpiresAt().isAfter(now)
                || !constantTimeEquals(account.accessCodeHash(), digest(code))) {
            audit("first_access", null, account == null ? null : account.id(), "rejected");
            return FirstAccessOutcome.INVALID_CODE;
        }
        String hash = passwords.encode(password);
        Query query = Query.query(Criteria.where("_id").is(account.id())
                .and("active").is(true)
                .and("passwordHash").is(null)
                .and("accessCodeHash").is(account.accessCodeHash())
                .and("accessCodeExpiresAt").gt(now)
                .and("credentialVersion").is(account.credentialVersion()));
        Update update = new Update().set("passwordHash", hash)
                .unset("accessCodeHash").unset("accessCodeExpiresAt")
                .set("credentialVersion", credentialVersion(account) + 1);
        Account updated = mongo.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), Account.class, ACCOUNTS);
        if (updated == null) {
            audit("first_access", null, account.id(), "rejected");
            return FirstAccessOutcome.INVALID_CODE;
        }
        revokePriorSessions(updated.id(), credentialVersion(updated));
        audit("first_access", updated.id(), updated.id(), "completed");
        return FirstAccessOutcome.COMPLETED;
    }

    public void changePassword(Principal actor, String currentPassword, String newPassword) {
        if (actor == null) {
            throw new OperatorAccountException(OperatorAccountException.Code.UNAUTHORIZED);
        }
        if (!validNewPassword(newPassword)) {
            throw new OperatorAccountException(OperatorAccountException.Code.INVALID_PASSWORD);
        }
        if (!validPassword(currentPassword)) {
            throw new OperatorAccountException(OperatorAccountException.Code.INVALID_CURRENT_PASSWORD);
        }
        Account account = mongo.findById(actor.id(), Account.class, ACCOUNTS);
        if (account == null || !account.active() || account.passwordHash() == null) {
            throw new OperatorAccountException(OperatorAccountException.Code.UNAUTHORIZED);
        }
        if (!passwords.matches(currentPassword, account.passwordHash())) {
            audit("password_change", actor.id(), account.id(), "rejected");
            throw new OperatorAccountException(OperatorAccountException.Code.INVALID_CURRENT_PASSWORD);
        }
        long nextVersion = credentialVersion(account) + 1;
        Query query = Query.query(Criteria.where("_id").is(account.id()).and("active").is(true)
                .and("passwordHash").is(account.passwordHash())
                .and("credentialVersion").is(account.credentialVersion()));
        Update update = new Update().set("passwordHash", passwords.encode(newPassword))
                .unset("accessCodeHash").unset("accessCodeExpiresAt").set("credentialVersion", nextVersion);
        if (mongo.updateFirst(query, update, ACCOUNTS).getMatchedCount() == 0) {
            throw new OperatorAccountException(OperatorAccountException.Code.UNAUTHORIZED);
        }
        revokePriorSessions(account.id(), nextVersion);
        audit("password_change", actor.id(), account.id(), "changed");
    }

    public AccountView deactivate(String actorId, String id) {
        Account account = findAccount(id);
        if ("CEO".equals(account.role())) {
            audit("account_deactivate", actorId, account.id(), "ceo_protected");
            throw new OperatorAccountException(OperatorAccountException.Code.CEO_PROTECTED);
        }
        if (!account.active()) {
            audit("account_deactivate", actorId, account.id(), "already_inactive");
            throw new OperatorAccountException(OperatorAccountException.Code.ACCOUNT_ALREADY_INACTIVE);
        }
        Query query = Query.query(Criteria.where("_id").is(account.id()).and("role").is("ATTENDANT")
                .and("active").is(true).and("credentialVersion").is(account.credentialVersion()));
        Update update = new Update().set("active", false)
                .unset("accessCodeHash").unset("accessCodeExpiresAt")
                .set("credentialVersion", credentialVersion(account) + 1);
        Account updated = mongo.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), Account.class, ACCOUNTS);
        if (updated == null) {
            Account current = findAccount(id);
            if ("CEO".equals(current.role())) {
                throw new OperatorAccountException(OperatorAccountException.Code.CEO_PROTECTED);
            }
            if (!current.active()) {
                throw new OperatorAccountException(OperatorAccountException.Code.ACCOUNT_ALREADY_INACTIVE);
            }
            throw new OperatorAccountException(OperatorAccountException.Code.CONFLICT);
        }
        revokePriorSessions(updated.id(), credentialVersion(updated));
        audit("account_deactivate", actorId, updated.id(), "deactivated");
        return view(updated);
    }

    public AccountView reactivate(String actorId, String id) {
        Account account = findAccount(id);
        if ("CEO".equals(account.role())) {
            audit("account_reactivate", actorId, account.id(), "ceo_protected");
            throw new OperatorAccountException(OperatorAccountException.Code.CEO_PROTECTED);
        }
        if (account.active()) {
            audit("account_reactivate", actorId, account.id(), "already_active");
            throw new OperatorAccountException(OperatorAccountException.Code.ACCOUNT_ALREADY_ACTIVE);
        }
        Query query = Query.query(Criteria.where("_id").is(id).and("role").is("ATTENDANT")
                .and("active").is(false));
        Update update = new Update().set("active", true);
        Account updated = mongo.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), Account.class, ACCOUNTS);
        if (updated == null) {
            Account current = findAccount(id);
            if ("CEO".equals(current.role())) {
                throw new OperatorAccountException(OperatorAccountException.Code.CEO_PROTECTED);
            }
            if (current.active()) {
                throw new OperatorAccountException(OperatorAccountException.Code.ACCOUNT_ALREADY_ACTIVE);
            }
            throw new OperatorAccountException(OperatorAccountException.Code.CONFLICT);
        }
        audit("account_reactivate", actorId, updated.id(), "reactivated");
        return view(updated);
    }

    public void auditDenied(String action, String actorId) {
        audit(action, actorId, null, "forbidden");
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
        if (account == null || !account.active() || account.passwordHash() == null
                || session.credentialVersion() == null
                || session.credentialVersion() != credentialVersion(account)) {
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

    private boolean consumeAttempt(String keyValue, Instant now) {
        long window = now.getEpochSecond() / LIMIT_WINDOW_SECONDS;
        Instant end = Instant.ofEpochSecond((window + 1) * LIMIT_WINDOW_SECONDS);
        Query key = Query.query(Criteria.where("_id").is(window + ":" + digest(keyValue)));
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

    private Account findAccount(String id) {
        if (id == null || id.isBlank()) {
            throw new OperatorAccountException(OperatorAccountException.Code.NOT_FOUND);
        }
        Account account = mongo.findById(id, Account.class, ACCOUNTS);
        if (account == null) {
            throw new OperatorAccountException(OperatorAccountException.Code.NOT_FOUND);
        }
        return account;
    }

    private void revokePriorSessions(String accountId, long currentVersion) {
        Query stale = Query.query(Criteria.where("accountId").is(accountId).orOperator(
                Criteria.where("credentialVersion").is(null),
                Criteria.where("credentialVersion").lt(currentVersion)));
        mongo.remove(stale, SESSIONS);
    }

    private static long credentialVersion(Account account) {
        return account.credentialVersion() == null ? 0 : account.credentialVersion();
    }

    private Account findCeo() {
        return mongo.findOne(Query.query(Criteria.where("role").is("CEO")), Account.class, ACCOUNTS);
    }

    private Principal principal(Account account) {
        return new Principal(account.id(), account.name(), account.email(), account.role());
    }

    private AccountView view(Account account) {
        return new AccountView(account.id(), account.name(), account.email(), account.role(), account.active());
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

    private boolean validNewPassword(String password) {
        if (password == null || password.isBlank()) {
            return false;
        }
        int bytes = password.getBytes(StandardCharsets.UTF_8).length;
        return bytes >= MIN_PASSWORD_BYTES && bytes <= 72;
    }

    private boolean validToken(String token) {
        return token != null && SESSION_TOKEN.matcher(token).matches();
    }

    private boolean constantTimeEquals(String left, String right) {
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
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

    private void audit(String action, String actorId, String subjectId, String result) {
        AUDIT.info("event=operator_identity at={} action={} actorId={} subjectId={} result={}",
                clock.instant(), action, safe(actorId), safe(subjectId), result);
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "-" : value.replaceAll("[\\r\\n]", "_");
    }

    public enum Limit { OK, UNAUTHORIZED, RATE_LIMITED }
    public enum FirstAccessOutcome { COMPLETED, INVALID_CODE, RATE_LIMITED }
    public record Login(Limit result, String token, Principal principal) {}
    public record Principal(String id, String name, String email, String role) {}
    public record AccountView(String id, String name, String email, String role, boolean active) {}
    public record IssuedAccess(AccountView account, String accessCode) {}
    private record Authorized(Principal principal) {}
    private record Account(@Id String id, String name, String email, String role, boolean active,
                           String passwordHash, String accessCodeHash, Instant accessCodeExpiresAt,
                           Long credentialVersion) {}
    private record Session(@Id String id, String accountId, Instant expiresAt, Instant absoluteExpiry,
                           Long credentialVersion) {}
    private record LoginCounter(@Id String id, long attempts, Instant expiresAt) {}
}

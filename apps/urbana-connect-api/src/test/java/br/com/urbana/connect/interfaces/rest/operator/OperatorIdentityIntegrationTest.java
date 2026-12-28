package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.identity.OperatorAccountException;
import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import jakarta.servlet.http.Cookie;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "operator.identity.enabled=true",
        "operator.identity.origin=https://panel.example.test",
        "hermes.poc.enabled=false",
        "operator.panel.enabled=false"
}, classes = {br.com.urbana.connect.UrbanaConnectApplication.class, OperatorIdentityIntegrationTest.TimeConfig.class})
@AutoConfigureMockMvc
@Testcontainers
class OperatorIdentityIntegrationTest {
    private static final String ORIGIN = "https://panel.example.test";
    private static final String SESSION = "/api/operator/session";
    private static final String EMAIL = "ceo@example.test";
    private static final String PASSWORD = "example long test password";

    @Container
    static final MongoDBContainer mongo = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongo.getReplicaSetUrl("operator-identity-test"));
    }

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongoTemplate;
    @Autowired OperatorIdentity identity;
    @Autowired MutableClock clock;

    @BeforeEach
    void bootstrapFixture() {
        clock.now = Instant.now();
        for (String collection : new String[]{"operator_accounts", "operator_sessions", "operator_login_limits"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        identity.bootstrapCeo(EMAIL, "CEO de teste", PASSWORD);
    }

    @Test
    void signsInWithNormalizedEmailAndEndsTheSession() throws Exception {
        Cookie cookie = sessionCookie(signIn(" CEO@EXAMPLE.TEST ", PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(EMAIL))
                .andExpect(jsonPath("$.role").value("CEO"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Secure")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("SameSite=Strict")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, not(containsString("Domain=")))));
        mvc.perform(get(SESSION).cookie(cookie))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
        mvc.perform(delete(SESSION).header(HttpHeaders.ORIGIN, ORIGIN).cookie(cookie))
                .andExpect(status().isNoContent());
        mvc.perform(get(SESSION).cookie(cookie)).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsForeignOriginAndDisabledAccountWithoutLeakingItsExistence() throws Exception {
        mvc.perform(post(SESSION).header(HttpHeaders.ORIGIN, "https://other.example.test")
                .contentType("application/json").content(credentials(EMAIL, PASSWORD)))
                .andExpect(status().isForbidden());
        Cookie cookie = sessionCookie(signIn(EMAIL, PASSWORD));
        mongoTemplate.updateFirst(Query.query(Criteria.where("email").is(EMAIL)),
                Update.update("active", false), "operator_accounts");
        String failure = signIn(EMAIL, PASSWORD).andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        signIn("missing@example.test", PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(content().string(failure));
        mvc.perform(get(SESSION).cookie(cookie)).andExpect(status().isUnauthorized());
    }

    @Test
    void repeatedFailuresTemporarilyLimitLogin() throws Exception {
        for (int step = 0; step < 5; step++) {
            signIn(EMAIL, "incorrect test password").andExpect(status().isUnauthorized());
        }
        signIn(EMAIL, PASSWORD).andExpect(status().isTooManyRequests());
        clock.advance(Duration.ofMinutes(16));
        signIn(EMAIL, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void consultationDoesNotExtendIdleExpiration() throws Exception {
        Cookie cookie = sessionCookie(signIn(EMAIL, PASSWORD));
        clock.advance(Duration.ofMinutes(29));
        mvc.perform(get(SESSION).cookie(cookie)).andExpect(status().isOk());
        clock.advance(Duration.ofMinutes(1));
        mvc.perform(get(SESSION).cookie(cookie)).andExpect(status().isUnauthorized());
    }

    @Test
    void activityExtendsIdleExpirationButCannotExtendAbsoluteExpiration() throws Exception {
        Cookie cookie = sessionCookie(signIn(EMAIL, PASSWORD));
        for (int step = 0; step < 29; step++) {
            clock.advance(Duration.ofMinutes(24));
            mvc.perform(post(SESSION + "/activity").header(HttpHeaders.ORIGIN, ORIGIN).cookie(cookie))
                    .andExpect(status().isNoContent());
        }
        clock.advance(Duration.ofMinutes(24));
        mvc.perform(get(SESSION).cookie(cookie)).andExpect(status().isUnauthorized());
    }

    @Test
    void bootstrapDoesNotOverwriteExistingAdministratorOrCreateASecondOne() throws Exception {
        identity.bootstrapCeo("CEO@EXAMPLE.TEST", "Outro nome", "unusable replacement password");
        assertThatThrownBy(() -> identity.bootstrapCeo("other@example.test", "Outra CEO", PASSWORD))
                .isInstanceOf(IllegalStateException.class);
        signIn(EMAIL, PASSWORD).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("CEO de teste"));
    }

    @Test
    void createsVersionedSessionsForExistingAccountsAndAfterPasswordRotation() throws Exception {
        Query account = Query.query(Criteria.where("email").is(EMAIL));
        mongoTemplate.updateFirst(account, new Update().unset("credentialVersion"), "operator_accounts");

        Cookie existing = sessionCookie(signIn(EMAIL, PASSWORD).andExpect(status().isOk()));
        assertThat(mongoTemplate.findOne(new Query(), Document.class, "operator_sessions")
                .get("credentialVersion", Number.class).longValue()).isZero();

        String replacement = "new example test password";
        mvc.perform(post(SESSION + "/password").header(HttpHeaders.ORIGIN, ORIGIN).cookie(existing)
                        .contentType("application/json").content("{\"currentPassword\":\"" + PASSWORD
                                + "\",\"newPassword\":\"" + replacement + "\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get(SESSION).cookie(existing)).andExpect(status().isUnauthorized());

        Cookie newSession = sessionCookie(signIn(EMAIL, replacement).andExpect(status().isOk()));
        mvc.perform(get(SESSION).cookie(newSession)).andExpect(status().isOk())
                .andExpect(jsonPath("$.credentialVersion").doesNotExist());
        Number accountVersion = mongoTemplate.findOne(account, Document.class, "operator_accounts")
                .get("credentialVersion", Number.class);
        Number sessionVersion = mongoTemplate.findOne(new Query(), Document.class, "operator_sessions")
                .get("credentialVersion", Number.class);
        assertThat(accountVersion.longValue()).isEqualTo(1);
        assertThat(sessionVersion.longValue()).isEqualTo(accountVersion.longValue());
    }

    @Test
    void bootstrapAndLoginUseTheSameUtf8PasswordLimit() throws Exception {
        mongoTemplate.remove(new Query(), "operator_accounts");
        String twelveBytes = "áéíóúç";
        identity.bootstrapCeo(EMAIL, "CEO de teste", twelveBytes);
        signIn(EMAIL, twelveBytes).andExpect(status().isOk());
    }

    @Test
    void rejectsInvalidBootstrapInputsTokensAndMissingAccounts() {
        assertThatThrownBy(() -> identity.bootstrapCeo(" ", "Nome", PASSWORD))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> identity.bootstrapCeo(EMAIL, " ", PASSWORD))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> identity.bootstrapCeo(EMAIL, "Nome", "short"))
                .isInstanceOf(IllegalStateException.class);
        identity.logout("invalid token");
        assertThat(identity.current("invalid token")).isEmpty();
        assertThat(identity.activity("invalid token")).isFalse();
        assertThat(identity.displayName(" ")).isEmpty();
        assertThat(identity.displayName("missing-id")).isEmpty();
        assertThatThrownBy(() -> identity.account(" ")).isInstanceOf(OperatorAccountException.class);
        assertThatThrownBy(() -> identity.account("missing-id")).isInstanceOf(OperatorAccountException.class);
        assertThatThrownBy(() -> identity.resetAccess("ceo", "missing-id"))
                .isInstanceOf(OperatorAccountException.class);
    }

    @Test
    void rejectsInvalidAttendantInputsAndPasswordChangesAndLongPasswords() throws Exception {
        OperatorIdentity.Principal ceo = identity.login(EMAIL, PASSWORD).principal();
        assertThatThrownBy(() -> identity.createAttendant(ceo.id(), " ", "novo@example.test"))
                .isInstanceOf(OperatorAccountException.class);
        assertThatThrownBy(() -> identity.createAttendant(ceo.id(), "Novo", "email-invalido"))
                .isInstanceOf(OperatorAccountException.class);
        assertThatThrownBy(() -> identity.changePassword(null, PASSWORD, "new long password"))
                .isInstanceOf(OperatorAccountException.class);
        assertThatThrownBy(() -> identity.changePassword(ceo, " ", "new long password"))
                .isInstanceOf(OperatorAccountException.class);
        assertThatThrownBy(() -> identity.changePassword(ceo, PASSWORD, "short"))
                .isInstanceOf(OperatorAccountException.class);
        assertThatThrownBy(() -> identity.changePassword(
                new OperatorIdentity.Principal("missing", "Sem conta", "missing@example.test", "ATTENDANT"),
                PASSWORD, "new long password")).isInstanceOf(OperatorAccountException.class);
        signIn(EMAIL, "á".repeat(40)).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsForeignOriginMalformedBodiesAndInvalidTrustedOriginConfiguration() throws Exception {
        mvc.perform(post(SESSION + "/first-access").header(HttpHeaders.ORIGIN, "https://other.example.test")
                        .contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(SESSION + "/first-access").header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType("application/json").content("{\"extra\":true}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(SESSION + "/activity").header(HttpHeaders.ORIGIN, "https://other.example.test"))
                .andExpect(status().isForbidden());
        mvc.perform(post(SESSION + "/activity").header(HttpHeaders.ORIGIN, ORIGIN))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete(SESSION).header(HttpHeaders.ORIGIN, "https://other.example.test"))
                .andExpect(status().isForbidden());
        mvc.perform(post(SESSION).header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType("application/json").content("{"))
                .andExpect(status().isBadRequest());
        assertThatThrownBy(() -> new OperatorSessionController(identity, "http://insecure.example.test"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private ResultActions signIn(String email, String password) throws Exception {
        return mvc.perform(post(SESSION).header(HttpHeaders.ORIGIN, ORIGIN).contentType("application/json")
                .content(credentials(email, password)));
    }

    private String credentials(String email, String password) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
    }

    private Cookie sessionCookie(ResultActions response) {
        String header = response.andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith("__Host-urbana-operator=");
        return new Cookie("__Host-urbana-operator", header.split(";", 2)[0].split("=", 2)[1]);
    }

    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary MutableClock identityClock() { return new MutableClock(); }
    }

    static final class MutableClock extends Clock {
        private Instant now = Instant.now();
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
        void advance(Duration duration) { now = now.plus(duration); }
    }
}

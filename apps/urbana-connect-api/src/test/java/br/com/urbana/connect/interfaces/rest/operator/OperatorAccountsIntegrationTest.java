package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.identity.OperatorIdentity;
import br.com.urbana.connect.domain.conversation.port.out.WhatsAppMessageGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "operator.identity.enabled=true",
        "operator.identity.origin=https://panel.example.test",
        "hermes.poc.enabled=false",
        "operator.panel.enabled=false"
}, classes = {br.com.urbana.connect.UrbanaConnectApplication.class,
        OperatorAccountsIntegrationTest.TimeConfig.class})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class OperatorAccountsIntegrationTest {
    private static final String ORIGIN = "https://panel.example.test";
    private static final String SESSION = "/api/operator/session";
    private static final String ACCOUNTS = "/api/operator/accounts";
    private static final String CEO_EMAIL = "ceo@example.test";
    private static final String CEO_PASSWORD = "example long test password";
    private static final String ATTENDANT_PASSWORD = "attendant definitive password";
    private static final String NEW_PASSWORD = "replacement definitive password";

    @Container
    static final MongoDBContainer mongo = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongo.getReplicaSetUrl("operator-accounts-test"));
    }

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongoTemplate;
    @Autowired OperatorIdentity identity;
    @Autowired ObjectMapper objectMapper;
    @Autowired MutableClock clock;
    @MockitoBean WhatsAppMessageGateway whatsapp;

    @BeforeEach
    void bootstrapFixture() {
        clock.now = Instant.now();
        for (String collection : new String[]{"operator_accounts", "operator_sessions", "operator_login_limits"}) {
            mongoTemplate.remove(new Query(), collection);
        }
        identity.bootstrapCeo(CEO_EMAIL, "CEO de teste", CEO_PASSWORD);
    }

    @Test
    void createsAttendantWithNormalizedEmailAndShowsTheCodeOnlyOnce() throws Exception {
        Cookie ceo = signInCookie(CEO_EMAIL, CEO_PASSWORD);
        String rawCode;
        String id;
        MvcResult created = mvc.perform(post(ACCOUNTS).header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Atendente Um", "email", " Atendente@Example.Test ",
                                "role", "ATTENDANT"))))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.name").value("Atendente Um"))
                .andExpect(jsonPath("$.email").value("atendente@example.test"))
                .andExpect(jsonPath("$.role").value("ATTENDANT"))
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.accessCode").isNotEmpty())
                .andReturn();
        JsonNode body = objectMapper.readTree(created.getResponse().getContentAsString());
        id = body.get("id").asText();
        rawCode = body.get("accessCode").asText();
        assertThat(rawCode).hasSizeGreaterThanOrEqualTo(32);

        mvc.perform(get(ACCOUNTS).cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$[0].email").value("atendente@example.test"))
                .andExpect(jsonPath("$[0].accessCode").doesNotExist());
        mvc.perform(get(ACCOUNTS + "/" + id).cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.accessCode").doesNotExist());

        Map<String, Object> stored = mongoTemplate.findOne(
                Query.query(Criteria.where("email").is("atendente@example.test")),
                Map.class, "operator_accounts");
        assertThat(stored).isNotNull();
        assertThat(stored.get("email")).isEqualTo("atendente@example.test");
        assertThat(stored.get("role")).isEqualTo("ATTENDANT");
        assertThat(stored.get("active")).isEqualTo(true);
        assertThat(stored.get("passwordHash")).isNull();
        assertThat(stored.get("accessCodeHash")).isNotNull().isNotEqualTo(rawCode);
        Instant expiry = ((Date) stored.get("accessCodeExpiresAt")).toInstant();
        assertThat(expiry).isAfter(clock.instant().plus(Duration.ofMinutes(29)))
                .isBefore(clock.instant().plus(Duration.ofMinutes(31)));

        signIn("atendente@example.test", "any password before first access")
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(whatsapp);
    }

    @Test
    void firstAccessDefinesTheDefinitivePasswordOnceAndRejectsWrongOrReusedCodes() throws Exception {
        Cookie ceo = signInCookie(CEO_EMAIL, CEO_PASSWORD);
        CreatedAttendant attendant = createAttendant(ceo, "Atendente Dois", "Atendente.Dois@Example.Test");

        firstAccess("atendente.dois@example.test", "wrong-code-value", ATTENDANT_PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_access_code"));
        String unknownEmailFailure = firstAccess("missing@example.test", attendant.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        firstAccess("atendente.dois@example.test", attendant.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isNoContent());

        firstAccess("atendente.dois@example.test", attendant.code(), NEW_PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(content().string(unknownEmailFailure));

        signIn("atendente.dois@example.test", ATTENDANT_PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(attendant.id()))
                .andExpect(jsonPath("$.role").value("ATTENDANT"));
        signIn("atendente.dois@example.test", "wrong password value")
                .andExpect(status().isUnauthorized());

        Map<String, Object> stored = mongoTemplate.findOne(
                Query.query(Criteria.where("email").is("atendente.dois@example.test")),
                Map.class, "operator_accounts");
        assertThat(String.valueOf(stored.get("passwordHash"))).startsWith("$2")
                .doesNotContain(ATTENDANT_PASSWORD);
        assertThat(stored.get("accessCodeHash")).isNull();
        assertThat(stored.get("accessCodeExpiresAt")).isNull();
    }

    @Test
    void firstAccessRejectsExpiredAndSupersededCodesAndShortPasswords() throws Exception {
        Cookie ceo = signInCookie(CEO_EMAIL, CEO_PASSWORD);
        CreatedAttendant attendant = createAttendant(ceo, "Atendente Três", "atendente.tres@example.test");

        firstAccess("atendente.tres@example.test", attendant.code(), "short")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_password"));

        clock.advance(Duration.ofMinutes(30).plusSeconds(1));
        firstAccess("atendente.tres@example.test", attendant.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_access_code"));

        clock.now = Instant.now();
        CreatedAttendant superseded = createAttendant(ceo, "Atendente Quatro", "atendente.quatro@example.test");
        MvcResult reset = mvc.perform(post(ACCOUNTS + "/" + superseded.id() + "/access-reset")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessCode").isNotEmpty())
                .andReturn();
        String replacement = objectMapper.readTree(reset.getResponse().getContentAsString())
                .get("accessCode").asText();
        assertThat(replacement).isNotEqualTo(superseded.code());

        firstAccess("atendente.quatro@example.test", superseded.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_access_code"));
        firstAccess("atendente.quatro@example.test", replacement, ATTENDANT_PASSWORD)
                .andExpect(status().isNoContent());
    }


    @Test
    void changesPasswordRevokesAllSessionsAndRejectsWrongOriginOrCurrentPassword() throws Exception {
        Cookie ceo = signInCookie(CEO_EMAIL, CEO_PASSWORD);
        CreatedAttendant attendant = createAttendant(ceo, "Atendente Senha", "atendente.senha@example.test");
        firstAccess("atendente.senha@example.test", attendant.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isNoContent());
        Cookie firstSession = signInCookie("atendente.senha@example.test", ATTENDANT_PASSWORD);
        Cookie secondSession = signInCookie("atendente.senha@example.test", ATTENDANT_PASSWORD);

        mvc.perform(post(SESSION + "/password").header(HttpHeaders.ORIGIN, "https://other.example.test")
                        .cookie(firstSession).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("currentPassword", ATTENDANT_PASSWORD,
                                "newPassword", NEW_PASSWORD))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));
        mvc.perform(post(SESSION + "/password").header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("currentPassword", ATTENDANT_PASSWORD, "newPassword", NEW_PASSWORD))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(post(SESSION + "/password").header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(firstSession).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("currentPassword", "wrong current password", "newPassword", NEW_PASSWORD))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_current_password"));
        mvc.perform(post(SESSION + "/password").header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(firstSession).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("currentPassword", ATTENDANT_PASSWORD, "newPassword", "short"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_password"));
        mvc.perform(post(SESSION + "/password").header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(firstSession).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("currentPassword", ATTENDANT_PASSWORD, "newPassword", NEW_PASSWORD,
                                "accountId", "someone-else"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
        mvc.perform(get(SESSION).cookie(firstSession)).andExpect(status().isOk());
        mvc.perform(get(SESSION).cookie(secondSession)).andExpect(status().isOk());

        mvc.perform(post(SESSION + "/password").header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(firstSession).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("currentPassword", ATTENDANT_PASSWORD, "newPassword", NEW_PASSWORD))))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, org.hamcrest.Matchers.containsString("Max-Age=0")));

        mvc.perform(get(SESSION).cookie(firstSession)).andExpect(status().isUnauthorized());
        mvc.perform(get(SESSION).cookie(secondSession)).andExpect(status().isUnauthorized());
        signIn("atendente.senha@example.test", ATTENDANT_PASSWORD).andExpect(status().isUnauthorized());
        signIn("atendente.senha@example.test", NEW_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void resetAccessRevokesSessionsAndRequiresNewPasswordBeforeData() throws Exception {
        Cookie ceo = signInCookie(CEO_EMAIL, CEO_PASSWORD);
        CreatedAttendant attendant = createAttendant(ceo, "Atendente Reset", "atendente.reset@example.test");
        firstAccess("atendente.reset@example.test", attendant.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isNoContent());
        Cookie session = signInCookie("atendente.reset@example.test", ATTENDANT_PASSWORD);

        MvcResult reset = mvc.perform(post(ACCOUNTS + "/" + attendant.id() + "/access-reset")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("atendente.reset@example.test"))
                .andExpect(jsonPath("$.accessCode").isNotEmpty())
                .andReturn();
        String newCode = objectMapper.readTree(reset.getResponse().getContentAsString())
                .get("accessCode").asText();
        mvc.perform(get(SESSION).cookie(session)).andExpect(status().isUnauthorized());
        signIn("atendente.reset@example.test", ATTENDANT_PASSWORD).andExpect(status().isUnauthorized());
        firstAccess("atendente.reset@example.test", newCode, NEW_PASSWORD)
                .andExpect(status().isNoContent());
        signIn("atendente.reset@example.test", NEW_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void deactivationInvalidatesSessionsAndReactivationRequiresNewLogin() throws Exception {
        Cookie ceo = signInCookie(CEO_EMAIL, CEO_PASSWORD);
        CreatedAttendant attendant = createAttendant(ceo, "Atendente Estado", "atendente.estado@example.test");
        firstAccess("atendente.estado@example.test", attendant.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isNoContent());
        Cookie oldSession = signInCookie("atendente.estado@example.test", ATTENDANT_PASSWORD);

        mvc.perform(post(ACCOUNTS + "/" + attendant.id() + "/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.accessCode").doesNotExist());
        mvc.perform(get(SESSION).cookie(oldSession)).andExpect(status().isUnauthorized());
        signIn("atendente.estado@example.test", ATTENDANT_PASSWORD).andExpect(status().isUnauthorized());
        mvc.perform(post(ACCOUNTS + "/" + attendant.id() + "/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("account_already_inactive"));
        mvc.perform(post(ACCOUNTS + "/" + attendant.id() + "/access-reset")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("account_inactive"));

        mvc.perform(post(ACCOUNTS + "/" + attendant.id() + "/reactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.accessCode").doesNotExist());
        mvc.perform(get(SESSION).cookie(oldSession)).andExpect(status().isUnauthorized());
        Cookie newSession = signInCookie("atendente.estado@example.test", ATTENDANT_PASSWORD);
        mvc.perform(get(SESSION).cookie(newSession)).andExpect(status().isOk());
        mvc.perform(post(ACCOUNTS + "/" + attendant.id() + "/reactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("account_already_active"));

        CreatedAttendant pending = createAttendant(ceo, "Atendente Pendente", "atendente.pendente@example.test");
        mvc.perform(post(ACCOUNTS + "/" + pending.id() + "/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isOk());
        firstAccess("atendente.pendente@example.test", pending.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isUnauthorized());
        mvc.perform(post(ACCOUNTS + "/" + pending.id() + "/reactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isOk());
        firstAccess("atendente.pendente@example.test", pending.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void attendantCannotAdministerAccountsAndNobodyCanElevateToCeoOrDisableTheCeo() throws Exception {
        Cookie ceo = signInCookie(CEO_EMAIL, CEO_PASSWORD);
        String ceoId = ceoId(ceo);
        CreatedAttendant attendant = createAttendant(ceo, "Atendente Comum", "atendente.comum@example.test");
        firstAccess("atendente.comum@example.test", attendant.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isNoContent());
        Cookie attendantSession = signInCookie("atendente.comum@example.test", ATTENDANT_PASSWORD);

        mvc.perform(get(ACCOUNTS)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("session_required"));
        mvc.perform(get(ACCOUNTS).cookie(attendantSession)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("forbidden"));
        mvc.perform(get(ACCOUNTS + "/" + ceoId).cookie(attendantSession))
                .andExpect(status().isForbidden());
        mvc.perform(post(ACCOUNTS).header(HttpHeaders.ORIGIN, ORIGIN).cookie(attendantSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Tentativa", "email", "tentativa@example.test",
                                "role", "CEO"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("forbidden"));
        mvc.perform(post(ACCOUNTS).header(HttpHeaders.ORIGIN, ORIGIN).cookie(attendantSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Tentativa", "email", "tentativa@example.test",
                                "role", "ATTENDANT"))))
                .andExpect(status().isForbidden());
        mvc.perform(post(ACCOUNTS + "/" + ceoId + "/access-reset")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(attendantSession))
                .andExpect(status().isForbidden());
        mvc.perform(post(ACCOUNTS + "/" + ceoId + "/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(attendantSession))
                .andExpect(status().isForbidden());
        mvc.perform(post(ACCOUNTS + "/" + ceoId + "/reactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(attendantSession))
                .andExpect(status().isForbidden());

        mvc.perform(post(ACCOUNTS).header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Nova CEO", "email", "outra.ceo@example.test",
                                "role", "CEO"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_role"));
        mvc.perform(get(ACCOUNTS).cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        mvc.perform(post(ACCOUNTS + "/" + ceoId + "/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ceo_protected"));
        mvc.perform(post(ACCOUNTS + "/" + ceoId + "/access-reset")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ceo_protected"));
        mvc.perform(post(ACCOUNTS + "/" + ceoId + "/reactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ceo_protected"));
        signIn(CEO_EMAIL, CEO_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void rejectsInvalidInputsUpdatesAndForeignOriginsWithTheContractedStatuses() throws Exception {
        Cookie ceo = signInCookie(CEO_EMAIL, CEO_PASSWORD);
        CreatedAttendant attendant = createAttendant(ceo, "Atendente Validação", "atendente.validacao@example.test");
        mvc.perform(post(ACCOUNTS).header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Sem Email"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
        mvc.perform(post(ACCOUNTS).header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Email Ruim", "email", "not-an-email"))))
                .andExpect(status().isBadRequest());
        mvc.perform(post(ACCOUNTS).header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Campo Extra", "email", "extra@example.test",
                                "actorId", "ceo"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
        mvc.perform(post(ACCOUNTS).cookie(ceo).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Sem Origem", "email", "sem.origem@example.test"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));
        mvc.perform(post(ACCOUNTS).header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Duplicada", "email", "ATENDENTE.VALIDACAO@example.test"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("email_in_use"));
        mvc.perform(get(ACCOUNTS + "/missing-account").cookie(ceo))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("account_not_found"));
        mvc.perform(post(ACCOUNTS + "/" + attendant.id() + "/deactivate")
                        .cookie(ceo))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("origin_not_allowed"));
        mvc.perform(post(SESSION + "/first-access").header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("email", "atendente.validacao@example.test",
                                "code", "valid-looking-code", "password", "short"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_password"));
        mvc.perform(post(SESSION + "/first-access").header(HttpHeaders.ORIGIN, ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("email", "atendente.validacao@example.test", "code", "x"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void concurrentCreationOfTheSameEmailInDifferentCaseProducesOnlyOneAccount() throws Exception {
        Cookie ceo = signInCookie(CEO_EMAIL, CEO_PASSWORD);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (String email : List.of("Concorrente@Example.Test", "concorrente@example.test")) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return mvc.perform(post(ACCOUNTS).header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(json(Map.of("name", "Atendente Concorrente", "email", email,
                                            "role", "ATTENDANT"))))
                            .andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : futures) {
                statuses.add(future.get());
            }
            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(mongoTemplate.count(Query.query(Criteria.where("email").is("concorrente@example.test")),
                "operator_accounts")).isEqualTo(1);
        mvc.perform(get(ACCOUNTS).cookie(ceo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.email == 'concorrente@example.test')]").isArray());
        mvc.perform(post(ACCOUNTS).header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Duplicada", "email", "CONCORRENTE@example.test"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("email_in_use"));
    }

    @Test
    void concurrentFirstAccessWithTheSameCodeSucceedsOnlyOnce() throws Exception {
        Cookie ceo = signInCookie(CEO_EMAIL, CEO_PASSWORD);
        CreatedAttendant attendant = createAttendant(ceo, "Atendente Concorrente", "atendente.concorrente@example.test");
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (String password : List.of(ATTENDANT_PASSWORD, NEW_PASSWORD)) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return firstAccess("atendente.concorrente@example.test", attendant.code(), password)
                            .andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : futures) {
                statuses.add(future.get());
            }
            assertThat(statuses).containsExactlyInAnyOrder(204, 401);
        } finally {
            pool.shutdownNow();
        }
        firstAccess("atendente.concorrente@example.test", attendant.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_access_code"));
    }

    @Test
    void firstAccessLimitsRepeatedCodeFailures() throws Exception {
        Cookie ceo = signInCookie(CEO_EMAIL, CEO_PASSWORD);
        CreatedAttendant attendant = createAttendant(ceo, "Atendente Limite", "atendente.limite@example.test");
        for (int attempt = 0; attempt < 5; attempt++) {
            firstAccess("atendente.limite@example.test", "wrong-code-" + attempt, ATTENDANT_PASSWORD)
                    .andExpect(status().isUnauthorized());
        }
        firstAccess("atendente.limite@example.test", attendant.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value("try_again_later"));
        clock.advance(Duration.ofMinutes(16));
        firstAccess("atendente.limite@example.test", attendant.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isNoContent());
    }

    @Test
    void auditsActorSubjectTimeAndResultWithoutSecrets(CapturedOutput output) throws Exception {
        Cookie ceo = signInCookie(CEO_EMAIL, CEO_PASSWORD);
        String ceoId = ceoId(ceo);
        CreatedAttendant attendant = createAttendant(ceo, "Atendente Auditoria", "atendente.auditoria@example.test");
        firstAccess("atendente.auditoria@example.test", attendant.code(), ATTENDANT_PASSWORD)
                .andExpect(status().isNoContent());
        Cookie attendantSession = signInCookie("atendente.auditoria@example.test", ATTENDANT_PASSWORD);
        mvc.perform(post(SESSION + "/password").header(HttpHeaders.ORIGIN, ORIGIN)
                        .cookie(attendantSession).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("currentPassword", ATTENDANT_PASSWORD, "newPassword", NEW_PASSWORD))))
                .andExpect(status().isNoContent());
        MvcResult reset = mvc.perform(post(ACCOUNTS + "/" + attendant.id() + "/access-reset")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isOk()).andReturn();
        String secondCode = objectMapper.readTree(reset.getResponse().getContentAsString())
                .get("accessCode").asText();
        firstAccess("atendente.auditoria@example.test", secondCode, ATTENDANT_PASSWORD)
                .andExpect(status().isNoContent());
        mvc.perform(post(ACCOUNTS + "/" + attendant.id() + "/deactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isOk());
        mvc.perform(post(ACCOUNTS + "/" + attendant.id() + "/reactivate")
                        .header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo))
                .andExpect(status().isOk());

        String audit = java.util.Arrays.stream((output.getOut() + output.getErr()).split("\\R"))
                .filter(line -> line.contains("event=operator_identity"))
                .collect(java.util.stream.Collectors.joining("\n"));
        assertThat(audit)
                .contains("event=operator_identity")
                .contains("at=")
                .contains("action=account_create actorId=" + ceoId + " subjectId=" + attendant.id()
                        + " result=created")
                .contains("action=first_access actorId=" + attendant.id()
                        + " subjectId=" + attendant.id() + " result=completed")
                .contains("action=password_change actorId=" + attendant.id()
                        + " subjectId=" + attendant.id() + " result=changed")
                .contains("action=access_reset actorId=" + ceoId + " subjectId=" + attendant.id()
                        + " result=issued")
                .contains("action=account_deactivate actorId=" + ceoId + " subjectId=" + attendant.id()
                        + " result=deactivated")
                .contains("action=account_reactivate actorId=" + ceoId + " subjectId=" + attendant.id()
                        + " result=reactivated");
        assertThat(audit)
                .doesNotContain(attendant.code())
                .doesNotContain(secondCode)
                .doesNotContain(ATTENDANT_PASSWORD)
                .doesNotContain(NEW_PASSWORD)
                .doesNotContain(CEO_PASSWORD);
    }

    private String ceoId(Cookie ceo) throws Exception {
        MvcResult result = mvc.perform(get(ACCOUNTS).cookie(ceo)).andExpect(status().isOk()).andReturn();
        for (JsonNode account : objectMapper.readTree(result.getResponse().getContentAsString())) {
            if ("CEO".equals(account.get("role").asText())) {
                return account.get("id").asText();
            }
        }
        throw new AssertionError("CEO account not found");
    }

    private ResultActions firstAccess(String email, String code, String password) throws Exception {
        return mvc.perform(post(SESSION + "/first-access").header(HttpHeaders.ORIGIN, ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("email", email, "code", code, "password", password))));
    }

    private ResultActions signIn(String email, String password) throws Exception {
        return mvc.perform(post(SESSION).header(HttpHeaders.ORIGIN, ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("email", email, "password", password))));
    }

    private Cookie signInCookie(String email, String password) throws Exception {
        String header = signIn(email, password).andExpect(status().isOk())
                .andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith("__Host-urbana-operator=");
        return new Cookie("__Host-urbana-operator", header.split(";", 2)[0].split("=", 2)[1]);
    }

    private CreatedAttendant createAttendant(Cookie ceo, String name, String email) throws Exception {
        MvcResult result = mvc.perform(post(ACCOUNTS).header(HttpHeaders.ORIGIN, ORIGIN).cookie(ceo)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", name, "email", email, "role", "ATTENDANT"))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        return new CreatedAttendant(body.get("id").asText(), body.get("accessCode").asText());
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private record CreatedAttendant(String id, String code) {}

    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary MutableClock accountsClock() { return new MutableClock(); }
    }

    static final class MutableClock extends Clock {
        private Instant now = Instant.now();
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
        void advance(Duration duration) { now = now.plus(duration); }
    }
}

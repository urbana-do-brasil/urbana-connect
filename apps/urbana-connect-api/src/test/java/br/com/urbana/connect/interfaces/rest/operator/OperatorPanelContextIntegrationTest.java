package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.OperatorPanelService;
import br.com.urbana.connect.domain.reception.port.out.ChannelAddressGateway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Full production-like wiring with the POC reception flow and the authorized
 * panel enabled. Isolated Mongo is used because the repositories under test
 * are mandatory production beans.
 */
@SpringBootTest(properties = {
        "hermes.poc.enabled=true",
        "operator.panel.enabled=true",
        "operator.panel.api-token=test-operator-token",
        "operator.panel.notifications.enabled=false",
        "hermes.poc.batch-flush-interval=24h"
})
@Testcontainers
class OperatorPanelContextIntegrationTest {
    @Container
    static MongoDBContainer mongoDBContainer = new MongoDBContainer("mongo:6.0.5");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", () -> mongoDBContainer.getReplicaSetUrl("operator-panel"));
    }

    @Autowired
    private ChannelAddressGateway channelAddressGateway;

    @Autowired
    private OperatorPanelService operatorPanelService;

    @Autowired
    private OperatorPanelController operatorPanelController;

    @Test
    void startsTheAuthorizedPanelWithItsMandatoryChannelAddressRepository() {
        assertThat(channelAddressGateway).isNotNull();
        assertThat(operatorPanelService).isNotNull();
        assertThat(operatorPanelController).isNotNull();
    }
}

package br.com.urbana.connect.application.operator.identity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Component
@ConditionalOnProperty(name = {"operator.identity.enabled", "operator.identity.bootstrap.enabled"},
        havingValue = "true")
class OperatorCeoBootstrap implements ApplicationRunner {
    private final OperatorIdentity identity;
    private final String email;
    private final String name;
    private final Path passwordFile;

    OperatorCeoBootstrap(OperatorIdentity identity,
                         @Value("${operator.identity.bootstrap.email}") String email,
                         @Value("${operator.identity.bootstrap.name}") String name,
                         @Value("${operator.identity.bootstrap.password-file}") Path passwordFile) {
        this.identity = identity;
        this.email = email;
        this.name = name;
        this.passwordFile = passwordFile;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        try {
            identity.bootstrapCeo(email, name, Files.readString(passwordFile).replaceFirst("\\R$", ""));
        } catch (IOException unavailable) {
            throw new IllegalStateException("Operator CEO bootstrap password file could not be read");
        }
    }
}

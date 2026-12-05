package br.com.urbana.connect.infrastructure.payment.asaas;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.web.client.RestClient;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@Isolated("The gateway's JDK client reads the JVM default SSL context")
class HttpAsaasConnectProxyTest {
    private static final String HOST = "127.0.0.1";
    private static final int ORIGIN_PORT = 443;
    private static final String KEY_ALIAS = "local-sandbox";
    private static final String FIXTURE_PASSWORD = "temporary-test-keystore";

    @TempDir
    Path temporaryDirectory;

    @Test
    void sendsTheAsaasRequestOverTlsAfterOpeningAConnectTunnel() throws Exception {
        SSLContext fixtureTls = fixtureTls();
        SSLContext previousTls = SSLContext.getDefault();
        SSLContext.setDefault(fixtureTls);
        try (var tasks = Executors.newVirtualThreadPerTaskExecutor();
             var proxy = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
            proxy.setSoTimeout(5_000);
            var exchange = tasks.submit(() -> acceptTunnel(proxy, fixtureTls));
            var gateway = new HttpAsaasPaymentGateway(RestClient.builder(),
                    "https://" + HOST + ":" + ORIGIN_PORT, "fixture-access-token", "urbana-connect-test",
                    Duration.ofSeconds(5), "http://" + HOST + ":" + proxy.getLocalPort());

            gateway.cancelCharge("pay_fixture");

            assertThat(exchange.get(5, TimeUnit.SECONDS))
                    .startsWith("DELETE /v3/payments/pay_fixture HTTP/1.1")
                    .contains("access_token: fixture-access-token");
        } finally {
            SSLContext.setDefault(previousTls);
        }
    }

    private static List<String> acceptTunnel(ServerSocket proxy, SSLContext fixtureTls) throws Exception {
        try (Socket tunnel = proxy.accept()) {
            tunnel.setSoTimeout(5_000);
            assertThat(readHeaders(tunnel)).first().isEqualTo("CONNECT " + HOST + ":" + ORIGIN_PORT + " HTTP/1.1");
            send(tunnel, "HTTP/1.1 200 Connection established\r\n\r\n");

            // Emulate the origin on the same socket after accepting CONNECT.
            try (SSLSocket origin = (SSLSocket) fixtureTls.getSocketFactory()
                    .createSocket(tunnel, HOST, ORIGIN_PORT, false)) {
                origin.setUseClientMode(false);
                List<String> request = readHeaders(origin);
                String body = "{\"id\":\"pay_fixture\",\"deleted\":true}";
                send(origin, "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                        + body.length() + "\r\nConnection: close\r\n\r\n" + body);
                return request;
            }
        }
    }

    private static List<String> readHeaders(Socket socket) throws Exception {
        var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        List<String> lines = new ArrayList<>();
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            lines.add(line);
        }
        return lines;
    }

    private static void send(Socket socket, String response) throws Exception {
        socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
    }

    private SSLContext fixtureTls() throws Exception {
        Path keystore = temporaryDirectory.resolve("sandbox.p12");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        Path keytoolLog = temporaryDirectory.resolve("keytool.log");
        Process process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", KEY_ALIAS,
                "-keyalg", "RSA", "-dname", "CN=" + HOST, "-ext", "SAN=IP:" + HOST, "-validity", "2",
                "-keystore", keystore.toString(), "-storetype", "PKCS12", "-storepass", FIXTURE_PASSWORD)
                .redirectErrorStream(true).redirectOutput(keytoolLog.toFile()).start();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("The fixture certificate could not be generated in time");
        }
        assertThat(process.exitValue()).as("keytool output: %s", Files.readString(keytoolLog)).isZero();

        char[] password = FIXTURE_PASSWORD.toCharArray();
        KeyStore privateKey = KeyStore.getInstance(keystore.toFile(), password);
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(privateKey, password);
        KeyStore trustedCertificates = KeyStore.getInstance("PKCS12");
        trustedCertificates.load(null, null);
        trustedCertificates.setCertificateEntry(KEY_ALIAS, privateKey.getCertificate(KEY_ALIAS));
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(trustedCertificates);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
        return context;
    }
}

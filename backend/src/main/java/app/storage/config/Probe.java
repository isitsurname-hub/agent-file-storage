package app.storage.config;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import javax.net.ssl.*;

public final class Probe {
    private static final String BASE = "https://localhost:8443";

    private static HttpResponse<String> get(HttpClient client, String url) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(6)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String check(HttpClient client, String path, int expected) throws Exception {
        var response = get(client, BASE + path);
        System.out.println(path + " " + response.statusCode());
        if (response.statusCode() != expected) throw new AssertionError(path);
        return response.body();
    }

    private static void reject(HttpClient client, String url) throws Exception {
        try {
            get(client, url);
            throw new AssertionError(url);
        } catch (SSLHandshakeException expected) {
            System.out.println(url + " TLS rejected: " + expected.getMessage());
        }
    }

    public static void main(String[] args) throws Exception {
        var trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        try (var input = Files.newInputStream(Path.of(args[0]))) {
            trust.setCertificateEntry("local", CertificateFactory.getInstance("X.509").generateCertificate(input));
        }
        var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(trust);
        var context = SSLContext.getInstance("TLS");
        context.init(null, factory.getTrustManagers(), null);
        try (var client = HttpClient.newBuilder().sslContext(context).build()) {
            check(client, "/internal/live", 204);
            if (args.length == 1) return;
            check(client, "/internal/ready", Integer.parseInt(args[1]));
            var html = check(client, "/", 200);
            var js = html.split("src=\"")[1].split("\"")[0];
            if (!check(client, js, 200).contains("Файловые операции")) throw new AssertionError(js);
            check(client, "/api/files", 403);
            check(client, "/private/data", 403);
            reject(client, "https://127.0.0.1:8443/");
            try (var defaults = HttpClient.newHttpClient()) {
                reject(defaults, BASE);
            }
            var plain = get(client, "http://127.0.0.1:8443/");
            System.out.println("HTTP " + plain.statusCode());
            if (plain.statusCode() != 400) throw new AssertionError("plaintext");
        }
    }
}

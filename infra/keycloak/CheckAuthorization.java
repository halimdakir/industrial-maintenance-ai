// Java 25 source-file smoke test. Never follows redirects or submits credentials.
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static java.nio.charset.StandardCharsets.UTF_8;

static final String ISSUER = "http://127.0.0.1:18080/realms/industrial-maintenance-dev";
static final String AUTH = ISSUER + "/protocol/openid-connect/auth"
        + "?client_id=maintenance-native-client&response_type=code"
        + "&state=probe&nonce=probe&redirect_uri=";
// RFC 7636 Appendix B test vector. A real login requires a fresh verifier.
static final String CHALLENGE = "&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
static final String METHOD = "&code_challenge_method=S256";

void main() throws IOException, InterruptedException {
    var loopback = InetAddress.ofLiteral("127.0.0.1");
    try (var http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(3)).build();
         var first = new ServerSocket(0, 1, loopback);
         var second = new ServerSocket(0, 1, loopback)) {
        for (var socket : List.of(first, second)) {
            var response = authorize(http, callback(socket), CHALLENGE + METHOD);
            require(response.statusCode() == 200 && response.body().contains("id=\"kc-form-login\""),
                    "Expected the Keycloak login form on port " + socket.getLocalPort());
        }

        String callback = callback(first);
        var scoped = authorize(http, callback, CHALLENGE + METHOD, "openid maintenance.status.read");
        require(scoped.statusCode() == 200 && scoped.body().contains("id=\"kc-form-login\""),
                "Expected a login form when requesting the optional read scope");

        for (String pkce : List.of("", METHOD, CHALLENGE,
                CHALLENGE + "&code_challenge_method=plain",
                CHALLENGE + "&code_challenge_method=S999")) {
            var response = authorize(http, callback, pkce);
            String location = response.headers().firstValue("Location").orElse("");
            require(response.statusCode() == 302 && location.startsWith(callback + "?"),
                    "Expected an error redirect to the reserved loopback port");
            var fields = List.of(URI.create(location).getQuery().split("&"));
            require(fields.containsAll(List.of("error=invalid_request", "state=probe", "iss=" + ISSUER))
                            && fields.stream().noneMatch(field -> field.startsWith("code=")),
                    "Expected a PKCE error without a code");
        }

        for (String invalid : List.of(callback + "/", callback + "/extra",
                callback + "?extra=1", callback + "#fragment",
                callback.replace("127.0.0.1", "localhost"),
                callback.replace("127.0.0.1", "192.0.2.1"),
                callback.replace("http:", "https:"))) {
            var response = authorize(http, invalid, CHALLENGE + METHOD);
            require(response.statusCode() == 400 && response.headers().firstValue("Location").isEmpty()
                            && response.body().contains("redirect_uri"),
                    "Expected rejection without a Location header for " + invalid);
        }
        IO.println("Passed: two loopback ports, optional scope request, five PKCE rejections and seven redirect rejections.");
    }
}

String callback(ServerSocket socket) {
    return "http://127.0.0.1:" + socket.getLocalPort() + "/oauth2/callback";
}

HttpResponse<String> authorize(HttpClient http, String callback, String pkce)
        throws IOException, InterruptedException {
    return authorize(http, callback, pkce, "openid");
}

HttpResponse<String> authorize(HttpClient http, String callback, String pkce, String scope)
        throws IOException, InterruptedException {
    var uri = URI.create(AUTH + URLEncoder.encode(callback, UTF_8)
            + "&scope=" + URLEncoder.encode(scope, UTF_8) + pkce);
    var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).build();
    return http.send(request, HttpResponse.BodyHandlers.ofString(UTF_8));
}

void require(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
}

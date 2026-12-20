// Java 25 source-file tool. Use Provision-Identities.ps1 for the local ACL and image checks.
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.security.SecureRandom;
import java.time.Duration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static java.nio.charset.StandardCharsets.UTF_8;

// Keep admin credentials and endpoints paired. No arbitrary host or credential path.
static final boolean DISPOSABLE = Boolean.getBoolean("maintenance.disposable");
static final String BASE = DISPOSABLE ? "http://127.0.0.1:18081" : "http://127.0.0.1:18080";
static final String REALM = "industrial-maintenance-dev";
static final String CLIENT = "maintenance-native-client";
static final String ROLE = "status-reader";
static final String SCOPE = "maintenance.status.read";
static final Path LOCAL = Path.of(DISPOSABLE ? ".cache/keycloak-verify" : ".cache/keycloak-dev");
static final JsonMapper JSON = JsonMapper.builder().build();

record Fixture(String username, boolean enabled, boolean reader) {}

static final List<Fixture> USERS = List.of(
        new Fixture("camille", true, true),
        new Fixture("alex", true, true),
        new Fixture("lou", true, true),
        new Fixture("intake-agent", true, false),
        new Fixture("disabled", false, false));

void main(String[] args) {
    if (args.length != 1 || !Set.of("check", "apply", "upgrade").contains(args[0])) {
        throw new IllegalArgumentException("Expected check, apply or upgrade");
    }
    try (var http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(3)).build()) {
        // A completed installation is verification-only, even if a grant was revoked.
        boolean complete = USERS.stream().allMatch(user -> Files.isRegularFile(receipt(user), LinkOption.NOFOLLOW_LINKS));
        var admin = new Admin(http, args[0].equals("apply") && !complete);
        boolean migrate = args[0].equals("upgrade");
        require(!migrate || complete, "migration requires existing fixtures");
        provision(admin, migrate);
        IO.println("Verified five identities, scope mappings and simulated claims. Writes: " + admin.writes);
    } catch (Exception failure) {
        // HTTP bodies, headers and parser exceptions can contain secrets.
        IO.println("Provisioning stopped. Check local access and stored configuration before retrying.");
        System.exit(1);
    }
}

static void require(boolean valid, String check) {
    if (!valid) {
        IO.println("Failed check: " + check);
        throw new IllegalStateException();
    }
}

static final class Admin {
    final HttpClient http;
    final String token;
    final boolean apply;
    int writes;

    Admin(HttpClient http, boolean apply) throws Exception {
        this.http = http;
        this.apply = apply;
        var properties = new Properties();
        try (var file = Files.newBufferedReader(LOCAL.resolve("bootstrap.conf"))) {
            properties.load(file);
        }
        String form = "grant_type=password&client_id=admin-cli&username="
                + URLEncoder.encode(properties.getProperty("bootstrap-admin-username"), UTF_8)
                + "&password=" + URLEncoder.encode(properties.getProperty("bootstrap-admin-password"), UTF_8);
        var request = HttpRequest.newBuilder(URI.create(BASE + "/realms/master/protocol/openid-connect/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .timeout(Duration.ofSeconds(10)).POST(HttpRequest.BodyPublishers.ofString(form)).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        require(response.statusCode() == 200, "local administration login");
        token = JSON.readTree(response.body()).required("access_token").asString();
    }

    HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(BASE + "/admin/realms/" + REALM + path))
                .header("Authorization", "Bearer " + token).timeout(Duration.ofSeconds(10));
    }

    JsonNode get(String path) throws Exception {
        var response = http.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        require(response.statusCode() == 200, "Admin GET returned HTTP " + response.statusCode());
        return JSON.readTree(response.body());
    }

    String change(String method, String path, Object body, int expected) throws Exception {
        require(apply, "unexpected configuration drift");
        var payload = body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body));
        var request = request(path).header("Content-Type", "application/json").method(method, payload).build();
        var response = http.send(request, HttpResponse.BodyHandlers.discarding());
        int status = response.statusCode();
        require(status == expected, "Admin " + method + " returned HTTP " + status);
        writes++;
        return response.headers().firstValue("Location").orElse("");
    }
}

void provision(Admin admin, boolean migrate) throws Exception {
    var realm = admin.get("");
    require(realm.path("realm").asString("").equals(REALM) && realm.required("enabled").asBoolean()
            && !realm.required("registrationAllowed").asBoolean(), "enabled realm and closed registration");
    var clients = admin.get("/clients?clientId=" + CLIENT);
    require(clients.size() == 1, "unique native client");
    String client = "/clients/" + clients.get(0).required("id").asString();
    var current = admin.get(client);
    verifyClient(current, migrate);
    boolean enabled = realm.required("revokeRefreshToken").asBoolean();
    require(realm.required("refreshTokenMaxReuse").asInt() == 0, "zero refresh reuse");
    require(enabled || migrate, "rotation disabled, review before explicit migration");
    configureScopes(admin, client);
    if (!"-".equals(current.path("attributes").path("post.logout.redirect.uris").asString(""))) {
        // Preserve the other client settings and disable Keycloak's default login-URI fallback.
        require(migrate, "lifecycle upgrade required");
        var attributes = (tools.jackson.databind.node.ObjectNode) current.required("attributes");
        attributes.put("post.logout.redirect.uris", "-");
        var request = admin.request(client).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(current))).build();
        var result = admin.http.send(request, HttpResponse.BodyHandlers.discarding());
        require(result.statusCode() == 204, "disable logout redirects");
        admin.writes++;
        verifyClient(admin.get(client), false);
    }
    if (!enabled) {
        // Only a fully verified installation can opt in. Never replay a realm export.
        var request = admin.request("").header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"revokeRefreshToken\":true,\"refreshTokenMaxReuse\":0}")).build();
        var result = admin.http.send(request, HttpResponse.BodyHandlers.discarding());
        require(result.statusCode() == 204, "enable rotation");
        admin.writes++;
        var updated = admin.get("");
        require(updated.required("revokeRefreshToken").asBoolean()
                && updated.required("refreshTokenMaxReuse").asInt() == 0, "rotation readback");
    }
}

void configureScopes(Admin admin, String client) throws Exception {
    var defaults = names(admin.get(client + "/default-client-scopes"));
    var optional = names(admin.get(client + "/optional-client-scopes"));
    require(defaults.containsKey("basic") && Set.of("web-origins", "acr", "profile", "roles", "basic", "email")
            .containsAll(defaults.keySet()), "known default scopes");
    require(Set.of("address", "phone", "offline_access", "organization", "microprofile-jwt", SCOPE)
            .containsAll(optional.keySet()), "known optional scopes");

    for (var user : USERS) {
        checkBinding(admin, user);
    }
    var role = readerRole(admin, client);
    String scopeId = gatedScope(admin, client, role);

    detachOthers(admin, client + "/default-client-scopes", defaults, "basic");
    detachOthers(admin, client + "/optional-client-scopes", optional, SCOPE);
    if (!optional.containsKey(SCOPE)) {
        admin.change("PUT", client + "/optional-client-scopes/" + scopeId, null, 204);
    }
    require(names(admin.get(client + "/default-client-scopes")).keySet().equals(Set.of("basic"))
            && names(admin.get(client + "/optional-client-scopes")).keySet().equals(Set.of(SCOPE)),
            "minimal client scopes");
    provisionUsers(admin, client, role);
}

JsonNode readerRole(Admin admin, String client) throws Exception {
    var role = names(admin.get(client + "/roles")).get(ROLE);
    if (role == null) {
        admin.change("POST", client + "/roles", Map.of("name", ROLE), 201);
        role = admin.get(client + "/roles/" + ROLE);
    }
    require(!role.required("composite").asBoolean(), "non-composite reader role");
    return role;
}

String gatedScope(Admin admin, String client, JsonNode role) throws Exception {
    var scope = names(admin.get("/client-scopes")).get(SCOPE);
    if (scope == null) {
        admin.change("POST", "/client-scopes", Map.of("name", SCOPE, "protocol", "openid-connect",
                "attributes", Map.of("include.in.token.scope", "true")), 201);
        scope = names(admin.get("/client-scopes")).get(SCOPE);
        admin.change("POST", "/client-scopes/" + scope.required("id").asString()
                + "/scope-mappings" + client, List.of(role), 204);
    }
    String scopeId = scope.required("id").asString();
    require(scope.required("protocol").asString().equals("openid-connect")
            && scope.path("attributes").path("include.in.token.scope").asString("").equals("true")
            && scope.path("protocolMappers").size() == 0, "operation scope settings");
    // A scope without role mappings is available to every user. Verify before linking.
    var mappings = admin.get("/client-scopes/" + scopeId + "/scope-mappings");
    var gates = mappings.path("clientMappings").path(CLIENT).path("mappings");
    require(mappings.path("realmMappings").size() == 0 && mappings.path("clientMappings").size() == 1
            && gates.size() == 1 && role.required("id").equals(gates.get(0).required("id")), "reader gate");
    return scopeId;
}

void provisionUsers(Admin admin, String client, JsonNode role) throws Exception {
    for (var user : USERS) {
        if (!Files.exists(receipt(user))) {
            createUser(admin, user, client, role);
        }
        var id = checkBinding(admin, user);
        require(id != null, "fixture binding");
        var roles = names(admin.get("/users/" + id + "/role-mappings" + client + "/composite"));
        require(roles.keySet().equals(user.reader() ? Set.of(ROLE) : Set.of()), "effective client roles");
        require(names(admin.get("/users/" + id + "/credentials"), "type").containsKey("password"),
                "password configured");
        if (user.enabled()) verifyExamples(admin, client, id, user.reader());
    }
}

// Keycloak's evaluation API returns example claims without a user sign-in or code exchange.
void verifyExamples(Admin admin, String client, String id, boolean reader) throws Exception {
    String base = client + "/evaluate-scopes/generate-example-";
    String query = "?userId=" + id + "&scope=openid";
    var login = admin.get(base + "access-token" + query);
    var scoped = admin.get(base + "access-token" + query + "%20" + SCOPE);
    var identity = admin.get(base + "id-token" + query + "%20" + SCOPE);
    require(!hasScope(login) && hasScope(scoped) == reader, "example operation scope");
    require(audience(scoped, "enterprise-api") && audience(identity, CLIENT)
            && !audience(identity, "enterprise-api"), "example audiences");
    for (var claims : List.of(login, scoped, identity)) {
        require(!claims.path("sub").asString("").isBlank(), "example subject");
        for (String field : List.of("name", "given_name", "family_name", "preferred_username", "email",
                "phone_number", "address", "organization", "groups", "resource_access", "realm_access")) {
            require(!claims.has(field), "unexpected example claim " + field);
        }
    }
}

boolean hasScope(JsonNode claims) {
    return List.of(claims.path("scope").asString("").split(" ")).contains(SCOPE);
}

boolean audience(JsonNode claims, String expected) {
    var aud = claims.required("aud");
    return aud.isArray() ? aud.valueStream().anyMatch(value -> expected.equals(value.asString()))
            : expected.equals(aud.asString());
}

Map<String, JsonNode> names(JsonNode values) {
    return names(values, "name");
}

Map<String, JsonNode> names(JsonNode values, String field) {
    require(values.isArray(), "list response");
    var results = new HashMap<String, JsonNode>();
    for (var value : values) {
        require(results.put(value.required(field).asString(), value) == null, "unique " + field);
    }
    return results;
}

void detachOthers(Admin admin, String path, Map<String, JsonNode> scopes, String keep) throws Exception {
    for (var entry : scopes.entrySet()) {
        if (!entry.getKey().equals(keep)) {
            admin.change("DELETE", path + "/" + entry.getValue().required("id").asString(), null, 204);
        }
    }
}

void verifyClient(JsonNode client, boolean migrate) throws IOException {
    var seed = JSON.readTree(Files.readAllBytes(Path.of("infra/keycloak/" + REALM + "-realm.json")))
            .required("clients").get(0);
    for (String key : List.of("clientId", "enabled", "protocol", "publicClient", "standardFlowEnabled",
            "implicitFlowEnabled", "directAccessGrantsEnabled", "serviceAccountsEnabled",
            "fullScopeAllowed", "redirectUris", "webOrigins")) {
        require(seed.required(key).equals(client.path(key)), "native client " + key);
    }
    for (String key : seed.required("attributes").propertyNames()) {
        if (migrate && key.equals("post.logout.redirect.uris")
                && Set.of("", "+").contains(client.path("attributes").path(key).asString(""))) continue;
        require(seed.path("attributes").get(key).equals(client.path("attributes").path(key)), key);
    }
    var mappers = client.required("protocolMappers");
    require(mappers.size() == 1 && mappers.get(0).path("protocolMapper").asString("").equals("oidc-audience-mapper"),
            "dedicated audience mapper");
    var expected = seed.required("protocolMappers").get(0).required("config");
    for (String key : expected.propertyNames()) {
        require(expected.get(key).equals(mappers.get(0).path("config").path(key)), "audience " + key);
    }
}

Path receipt(Fixture user) {
    return LOCAL.resolve("fixtures").resolve(user.username() + ".json");
}

// Never adopt a matching name, re-enable an account or re-grant a revoked role on a rerun.
String checkBinding(Admin admin, Fixture user) throws Exception {
    var found = admin.get("/users?exact=true&username=" + user.username());
    Path path = receipt(user);
    require(found.isArray(), "exact user search");
    if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
        require(admin.apply && found.isEmpty(), "new fixture requires an unused login");
        return null;
    }
    require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && found.size() == 1, "local fixture receipt");
    var saved = JSON.readTree(Files.readAllBytes(path));
    require(saved.required("password").asString().length() == 43, "local credential record");
    var current = found.get(0);
    require(user.username().equals(current.required("username").asString())
            && saved.required("id").equals(current.required("id"))
            && current.required("enabled").asBoolean() == user.enabled(), "identity continuity");
    return current.required("id").asString();
}

void createUser(Admin admin, Fixture user, String client, JsonNode role) throws Exception {
    byte[] random = new byte[32];
    new SecureRandom().nextBytes(random);
    String password = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    String login = user.username();
    var account = Map.of("username", login, "enabled", user.enabled(),
            "firstName", "Synthetic", "lastName", login, "email", login + "@example.invalid",
            "credentials", List.of(Map.of("type", "password", "value", password, "temporary", false)));
    String location = admin.change("POST", "/users", account, 201);
    String id = UUID.fromString(location.substring(location.lastIndexOf('/') + 1)).toString();
    var receipt = Map.of("id", id, "username", login, "password", password);
    Files.write(receipt(user), JSON.writeValueAsBytes(receipt), StandardOpenOption.CREATE_NEW);
    if (user.reader()) {
        admin.change("POST", "/users/" + id + "/role-mappings" + client, List.of(role), 204);
    }
}

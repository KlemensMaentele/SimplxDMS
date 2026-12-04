package web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.SignedJWT;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Google authorization-code flow with state, nonce and locally verified ID tokens. */
final class GoogleLogin {
    private static final URI TOKEN_URL = URI.create("https://oauth2.googleapis.com/token");
    private static final URI KEYS_URL = URI.create("https://www.googleapis.com/oauth2/v3/certs");
    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private volatile JWKSet cachedKeys;
    private volatile long keysExpires;

    GoogleLogin(String publicUrl) {
        this(publicUrl, System.getenv("SIMPLXDMS_GOOGLE_CLIENT_ID"),
                System.getenv("SIMPLXDMS_GOOGLE_CLIENT_SECRET"));
    }

    GoogleLogin(String publicUrl, String clientId, String clientSecret) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        redirectUri = publicUrl + "/auth/google/callback";
    }

    boolean enabled() { return clientId != null && !clientId.isBlank() && clientSecret != null && !clientSecret.isBlank(); }

    record Start(String state, String url) {}
    record Identity(String sub, String email, Long linkUserId) {}
    private record Pending(String nonce, Long linkUserId, long expiresAt) {}

    Start start(Long linkUserId) {
        if (!enabled()) throw new AccountStore.AccountError("Google-Anmeldung ist auf diesem Server nicht eingerichtet.");
        pending.entrySet().removeIf(item -> item.getValue().expiresAt < System.currentTimeMillis());
        String state = random();
        String nonce = random();
        pending.put(state, new Pending(nonce, linkUserId, System.currentTimeMillis() + 10 * 60_000L));
        String url = "https://accounts.google.com/o/oauth2/v2/auth?" + form(Map.of(
                "client_id", clientId, "redirect_uri", redirectUri, "response_type", "code",
                "scope", "openid email", "state", state, "nonce", nonce));
        return new Start(state, url);
    }

    Identity finish(String state, String cookieState, String code) throws Exception {
        Pending flow = state == null ? null : pending.remove(state);
        if (flow == null || cookieState == null || !state.equals(cookieState)
                || flow.expiresAt < System.currentTimeMillis() || code == null || code.isBlank())
            throw new AccountStore.AccountError("Google-Anmeldung ist abgelaufen. Bitte erneut versuchen.");
        HttpRequest request = HttpRequest.newBuilder(TOKEN_URL).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(Map.of(
                        "code", code, "client_id", clientId, "client_secret", clientSecret,
                        "redirect_uri", redirectUri, "grant_type", "authorization_code")))).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200)
            throw new AccountStore.AccountError("Google-Anmeldung fehlgeschlagen. Bitte erneut versuchen.");
        JsonNode token = json.readTree(response.body());
        String idToken = token.path("id_token").asText("");
        if (idToken.isBlank()) throw new AccountStore.AccountError("Google hat kein ID-Token zurückgegeben.");
        var claims = verify(idToken, flow.nonce);
        return new Identity(claims.getSubject(), claims.getStringClaim("email"), flow.linkUserId);
    }

    private com.nimbusds.jwt.JWTClaimsSet verify(String idToken, String nonce) throws Exception {
        SignedJWT jwt = SignedJWT.parse(idToken);
        if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm()))
            throw new AccountStore.AccountError("Ungültiges Google-ID-Token.");
        RSAKey key = findKey(jwt.getHeader().getKeyID(), false);
        if (key == null) key = findKey(jwt.getHeader().getKeyID(), true);
        return verifySigned(jwt, key, nonce);
    }

    com.nimbusds.jwt.JWTClaimsSet verifySigned(SignedJWT jwt, RSAKey key, String nonce) throws Exception {
        if (key == null || !JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())
                || !jwt.verify(new RSASSAVerifier(key.toRSAPublicKey())))
            throw new AccountStore.AccountError("Google-ID-Token konnte nicht geprüft werden.");
        var claims = jwt.getJWTClaimsSet();
        Date expiry = claims.getExpirationTime();
        Date issued = claims.getIssueTime();
        String issuer = claims.getIssuer();
        Object verified = claims.getClaim("email_verified");
        if (!("https://accounts.google.com".equals(issuer) || "accounts.google.com".equals(issuer))
                || !claims.getAudience().contains(clientId)
                || expiry == null || expiry.toInstant().isBefore(Instant.now())
                || issued == null || issued.toInstant().isAfter(Instant.now().plusSeconds(60))
                || !nonce.equals(claims.getStringClaim("nonce"))
                || !(Boolean.TRUE.equals(verified) || "true".equals(verified))
                || claims.getSubject() == null || claims.getSubject().isBlank()
                || claims.getStringClaim("email") == null)
            throw new AccountStore.AccountError("Google-ID-Token enthält ungültige Angaben.");
        return claims;
    }

    private RSAKey findKey(String kid, boolean refresh) throws Exception {
        if (kid == null || kid.isBlank()) return null;
        if (refresh || cachedKeys == null || keysExpires < System.currentTimeMillis()) loadKeys(refresh);
        var key = cachedKeys.getKeyByKeyId(kid);
        return key instanceof RSAKey rsa ? rsa : null;
    }

    private synchronized void loadKeys(boolean force) throws Exception {
        if (!force && cachedKeys != null && keysExpires > System.currentTimeMillis()) return;
        HttpRequest request = HttpRequest.newBuilder(KEYS_URL).timeout(Duration.ofSeconds(10)).GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new AccountStore.AccountError("Google-Schlüssel konnten nicht geladen werden.");
        cachedKeys = JWKSet.parse(response.body());
        keysExpires = System.currentTimeMillis() + 60 * 60_000L;
    }

    private static String random() {
        byte[] value = new byte[32];
        new SecureRandom().nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static String form(Map<String, String> fields) {
        StringBuilder text = new StringBuilder();
        fields.forEach((key, value) -> {
            if (!text.isEmpty()) text.append('&');
            text.append(URLEncoder.encode(key, StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
        });
        return text.toString();
    }
}

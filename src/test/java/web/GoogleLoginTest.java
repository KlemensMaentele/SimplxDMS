package web;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;

import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.*;

class GoogleLoginTest {
    @Test
    void acceptsOnlySignedTokensForTheRightClientAndFlow() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        var key = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate()).keyID("test-key").build();
        GoogleLogin login = new GoogleLogin("https://dms.example.org", "client-id", "secret");
        var good = signed(key, "client-id", "nonce-one", new Date(System.currentTimeMillis() + 60_000));
        assertEquals("google-user-123", login.verifySigned(good, key.toPublicJWK(), "nonce-one").getSubject());
        assertThrows(AccountStore.AccountError.class,
                () -> login.verifySigned(good, key.toPublicJWK(), "another-nonce"));
        assertThrows(AccountStore.AccountError.class,
                () -> login.verifySigned(signed(key, "other-client", "nonce-one",
                        new Date(System.currentTimeMillis() + 60_000)), key.toPublicJWK(), "nonce-one"));
        assertThrows(AccountStore.AccountError.class,
                () -> login.verifySigned(signed(key, "client-id", "nonce-one",
                        new Date(System.currentTimeMillis() - 60_000)), key.toPublicJWK(), "nonce-one"));
        var unrelated = generator.generateKeyPair();
        var otherKey = new RSAKey.Builder((RSAPublicKey) unrelated.getPublic()).build();
        assertThrows(AccountStore.AccountError.class,
                () -> login.verifySigned(good, otherKey, "nonce-one"));
    }

    private static SignedJWT signed(RSAKey key, String audience, String nonce, Date expiry) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer("https://accounts.google.com")
                .audience(audience).subject("google-user-123")
                .issueTime(new Date(System.currentTimeMillis() - 1000)).expirationTime(expiry)
                .claim("nonce", nonce).claim("email", "user@example.org")
                .claim("email_verified", true).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test-key").build(), claims);
        jwt.sign(new RSASSASigner(key.toPrivateKey()));
        return jwt;
    }
}

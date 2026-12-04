package web;

import database.dao.VereinDao;
import database.model.Verein;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AccountStoreTest {
    @TempDir Path directory;

    @Test
    void passwordsSessionsAndGoogleLinksStayWithTheSameAccount() throws Exception {
        AccountStore accounts = new AccountStore(directory);
        var user = accounts.register(" One@Example.com ", "a-long-passphrase-123");
        assertEquals("one@example.com", user.email());
        assertThrows(AccountStore.AccountError.class,
                () -> accounts.login("one@example.com", "wrong-password"));
        assertEquals(user.id(), accounts.login("one@example.com", "a-long-passphrase-123").id());
        assertThrows(AccountStore.AccountError.class,
                () -> accounts.register("ONE@example.com", "another-long-password"));

        var session = accounts.createSession(user);
        assertEquals(user.id(), new AccountStore(directory).sessionUser(session.token()).id());
        assertThrows(AccountStore.AccountError.class,
                () -> accounts.googleUser("google-sub-one", "one@example.com", null));
        assertEquals(user.id(), accounts.googleUser("google-sub-one", "one@example.com", user.id()).id());
        assertEquals(user.id(), accounts.googleUser("google-sub-one", "one@example.com", null).id());
        accounts.logout(session.token());
        assertNull(accounts.sessionUser(session.token()));
    }

    @Test
    void tournamentDatabasesAreIsolatedByAccountId() throws Exception {
        AccountStore accounts = new AccountStore(directory);
        long first = accounts.register("first@example.com", "a-long-passphrase-123").id();
        long second = accounts.register("second@example.com", "a-long-passphrase-456").id();
        UserData data = new UserData(directory);
        try (var db = data.open(first)) {
            Verein club = new Verein();
            club.setName("Only first account");
            club.setFarbe("#1E90FF");
            new VereinDao(db).insert(club);
        }
        try (var db = data.open(second)) {
            assertTrue(new VereinDao(db).findAll().isEmpty());
        }
        try (var db = new UserData(directory).open(first)) {
            assertEquals("Only first account", new VereinDao(db).findAll().get(0).getName());
        }
    }
}

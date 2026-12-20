package lab.control.runner;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BenignSessionTest {
    @Test
    void shopperFactoryBuildsDefaultV0Sequence() {
        BenignSession session = BenignSession.shopper(
                "198.51.100.10", "cs_benign_01", "password-secret", "Keyboard", 4L, 2);

        assertThat(session.profile()).isEqualTo("shopper");
        assertThat(session.clientIp()).isEqualTo("198.51.100.10");
        assertThat(session.actions()).containsExactly(
                new BenignAction.Login("cs_benign_01", "password-secret"),
                new BenignAction.BrowseCatalog("Keyboard"),
                new BenignAction.SetCartItem(4L, 2));
        assertThat(session.toString()).doesNotContain("password-secret");
    }

    @Test
    void supportsFullLifecycleIncludingRegistrationErrorsMultipleOrdersAndRetries() {
        BenignSession session = new BenignSession("full-flow", "198.51.100.20", List.of(
                new BenignAction.Register("new_user_1", "password-secret", "User", "not-an-email", 400),
                new BenignAction.Register("new_user_1", "password-secret", "User", "new_user_1@example.com", 201),
                BenignAction.Login.expecting("new_user_1@example.com", "password-secret", 400),
                BenignAction.Login.expecting("new_user_1", "wrong-pass1", 401),
                BenignAction.Login.expecting("new_user_1", "password-secret", 200, 429),
                BenignAction.GetProfile.registered(),
                new BenignAction.BrowseCatalog("Keyboard"),
                new BenignAction.SetCartItem(1L, 2),
                new BenignAction.SelectCoupon("NO_SUCH_CODE", 404),
                new BenignAction.SelectCoupon("VALID10"),
                new BenignAction.GetCart(),
                new BenignAction.Checkout("checkout-key-0001"),
                new BenignAction.RetryCheckout(),
                new BenignAction.SetCartItem(2L, 1),
                new BenignAction.Checkout("checkout-key-0002"),
                BenignAction.GetOrder.created(0),
                BenignAction.GetOrder.created(1),
                BenignAction.GetOrder.latest()));

        assertThat(session.profile()).isEqualTo("full-flow");
        assertThat(session.actions()).hasSize(18);
        assertThat(session.toString()).doesNotContain("password-secret", "wrong-pass1");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "UPPER", "-bad", "bad space", "a_very_long_profile_name_exceeding_forty_eight_ch"})
    void rejectsInvalidProfileNames(String profile) {
        List<BenignAction> actions = List.of(new BenignAction.Login("cs_benign_01", "password-secret"));

        assertThatThrownBy(() -> new BenignSession(profile, "198.51.100.10", actions))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInvalidActionSequencesBeforeExecution() {
        var authLogin = new BenignAction.Login("cs_benign_01", "password-secret");
        var failedLogin = BenignAction.Login.expecting("cs_benign_01", "wrong-pass1", 401);

        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(
                failedLogin, new BenignAction.BrowseCatalog(null))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(
                new BenignAction.Register("new_user_1", "password-secret", "User", "u@example.com"),
                new BenignAction.BrowseCatalog(null))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(
                authLogin, BenignAction.GetProfile.registered())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(
                authLogin, new BenignAction.Checkout("checkout-key-0001"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(
                authLogin, new BenignAction.GetCart(),
                new BenignAction.Checkout("checkout-key-0001"),
                new BenignAction.Checkout("checkout-key-0002"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(
                authLogin, new BenignAction.RetryCheckout())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(
                authLogin, BenignAction.GetOrder.latest())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(
                authLogin, new BenignAction.GetCart(),
                new BenignAction.Checkout("checkout-key-0001"),
                BenignAction.GetOrder.created(1))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(
                authLogin, new BenignAction.GetCart(),
                new BenignAction.Login("bola_benign_01", "password-secret"),
                new BenignAction.Checkout("checkout-key-0001"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(
                BenignAction.Login.expecting("cs_benign_01", "password-secret", 200, 401),
                new BenignAction.GetCart())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(
                BenignAction.Login.expecting("cs_benign_01", "password-secret", 200, 400),
                new BenignAction.BrowseCatalog(null))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(
                new BenignAction.Register("alice_01", "password-secret", "Alice", "alice@example.com", 201),
                new BenignAction.Login("bob_01", "password-secret"),
                new BenignAction.Login("alice_01", "password-secret"),
                BenignAction.GetProfile.registered())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("full-shopper", "bad-family", "198.51.100.10", List.of(authLogin)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(new BenignSession("198.51.100.10", List.of(
                BenignAction.Login.expecting("cs_benign_01", "password-secret", 200, 401))).actions())
                .hasSize(1);
        assertThat(new BenignSession("198.51.100.10", List.of(
                BenignAction.Login.expecting("cs_benign_01", "password-secret", 200, 429),
                new BenignAction.GetCart())).actions())
                .hasSize(2);
    }

    @Test
    void rejectsInvalidNewActionParameters() {
        assertThatThrownBy(() -> BenignAction.Login.expecting("cs_benign_01", "password-secret", 500))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignAction.Register("ab", "password-secret", "User", "u@example.com", 201))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignAction.Register("new_user_1", "password-secret", "User", "u@example.com", 200))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignAction.GetProfile(0L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignAction.SelectCoupon("bad code!", 200))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignAction.SelectCoupon("VALID10", 400))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignAction.SelectCoupon("VALID10", 500))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignAction.Checkout("too-short"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BenignAction.GetOrder.byId(0L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BenignAction.GetOrder.created(-1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptsBoundaryValuesForCatalogAndCartActions() {
        assertThat(new BenignAction.BrowseCatalog(null).query()).isNull();
        assertThat(new BenignAction.BrowseCatalog("").query()).isEmpty();
        assertThat(new BenignAction.BrowseCatalog("a".repeat(120)).query()).hasSize(120);
        assertThat(new BenignAction.SetCartItem(1L, 1)).isEqualTo(new BenignAction.SetCartItem(1L, 1));
        assertThat(new BenignAction.SetCartItem(9007199254740991L, 99).quantity()).isEqualTo(99);
    }

    @Test
    void makesAnImmutableCopyOfActions() {
        List<BenignAction> mutable = new ArrayList<>();
        mutable.add(new BenignAction.Login("cs_benign_01", "password-secret"));
        BenignSession session = new BenignSession("198.51.100.10", mutable);

        mutable.add(new BenignAction.BrowseCatalog(null));

        assertThat(session.actions()).hasSize(1);
        assertThatThrownBy(() -> session.actions().add(new BenignAction.BrowseCatalog(null)))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "1", "1234567890123456789012345678901234567890123456"})
    void rejectsInvalidClientAddresses(String clientIp) {
        List<BenignAction> actions = List.of(new BenignAction.Login("cs_benign_01", "password-secret"));

        assertThatThrownBy(() -> new BenignSession(clientIp, actions))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsEmptyNullOrNonLoginStartingSessions() {
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", List.of(new BenignAction.BrowseCatalog("mouse"))))
                .isInstanceOf(IllegalArgumentException.class);
        List<BenignAction> withNull = new ArrayList<>();
        withNull.add(new BenignAction.Login("cs_benign_01", "password-secret"));
        withNull.add(null);
        assertThatThrownBy(() -> new BenignSession("198.51.100.10", withNull))
                .isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest
    @CsvSource({
            "ab, password123",
            "UPPER, password123",
            "bad-login, password123",
            "cs_benign_01, short77"
    })
    void rejectsInvalidLoginCredentials(String login, String password) {
        assertThatThrownBy(() -> new BenignAction.Login(login, password))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsTooLongPasswordAndSearchQuery() {
        assertThatThrownBy(() -> new BenignAction.Login("cs_benign_01", "p".repeat(73)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BenignAction.BrowseCatalog("q".repeat(121)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({
            "0, 1",
            "-1, 1",
            "9007199254740992, 1",
            "1, 0",
            "1, -5",
            "1, 100"
    })
    void rejectsInvalidCartItemParameters(long productId, int quantity) {
        assertThatThrownBy(() -> new BenignAction.SetCartItem(productId, quantity))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

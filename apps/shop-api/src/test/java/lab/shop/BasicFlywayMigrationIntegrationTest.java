package lab.shop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public abstract class BasicFlywayMigrationIntegrationTest extends PostgreSQLIntegrationTest {

    private static final List<String> BASE_TABLES = List.of(
            "users", "products", "carts", "cart_items", "orders", "order_items", "coupons"
    );

    @Autowired
    protected JdbcClient jdbcClient;

    @ParameterizedTest(name = "Таблица {0}")
    @ValueSource(strings = {"users", "products", "carts", "cart_items", "orders", "order_items", "coupons"})
    @DisplayName("Присутствуют таблицы базовой миграции")
    void shouldContainBaseTables(String tableName) {
        Integer count = jdbcClient.sql(
                        "SELECT count(*) FROM information_schema.tables " +
                                "WHERE table_schema = 'public' AND table_name = ?"
                )
                .param(tableName)
                .query(Integer.class)
                .single();

        assertThat(count)
                .as("Таблица '%s' должна присутствовать в базовой миграции", tableName)
                .isOne();
    }

    @Test
    @DisplayName("Все миграции применены успешно")
    void allMigrationsSucceeded() {
        Integer failed = adminJdbc.sql(
                        "SELECT count(*) FROM flyway_schema_history WHERE success = false")
                .query(Integer.class)
                .single();
        assertThat(failed)
                .as("Не должно быть неуспешных миграций")
                .isZero();
    }

    @Test
    @DisplayName("Функция check_business_invariants установлена и возвращает 0 нарушений на пустой БД")
    void invariantsFunctionWorksOnEmptyDatabase() {
        Integer violations = adminJdbc.sql("""
                        SELECT count(*)
                        FROM check_business_invariants('{"catalog":[],"coupons":[],"couponCounters":[],"orderIds":[]}'::jsonb)
                        """)
                .query(Integer.class)
                .single();

        assertThat(violations).isZero();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("Runtime работает под ролью shop_app без DDL, TRUNCATE и лишних прав, а shop_migrator не имеет прав администратора")
    void runtimeRoleHasMinimalDmlWithoutDdlOrTruncate() {
        assertThat(jdbcClient.sql("SELECT current_user").query(String.class).single())
                .isEqualTo("shop_app");

        assertThat(adminJdbc.sql("SELECT has_database_privilege('shop_app', current_database(), 'CREATE')")
                .query(Boolean.class).single()).isFalse();
        assertThat(adminJdbc.sql("SELECT has_schema_privilege('shop_app', 'public', 'CREATE')")
                .query(Boolean.class).single()).isFalse();
        assertThatThrownBy(() -> jdbcClient.sql("CREATE TABLE forbidden_ddl_test (id bigint)").update())
                .isInstanceOf(DataAccessException.class);

        for (String table : BASE_TABLES) {
            assertThat(hasTablePrivilege("public." + table, "TRUNCATE"))
                    .as("shop_app не должен иметь TRUNCATE на %s", table)
                    .isFalse();
        }

        assertThat(hasTablePrivilege("public.flyway_schema_history", "SELECT")).isFalse();
        assertThat(adminJdbc.sql("SELECT has_function_privilege('shop_app', 'public.check_business_invariants(jsonb)', 'EXECUTE')")
                .query(Boolean.class).single()).isFalse();

        for (String privilege : List.of("INSERT", "UPDATE", "DELETE")) {
            assertThat(hasTablePrivilege("public.products", privilege)).isFalse();
        }
        for (String table : List.of("users", "orders", "order_items")) {
            for (String privilege : List.of("UPDATE", "DELETE")) {
                assertThat(hasTablePrivilege("public." + table, privilege)).isFalse();
            }
        }
        for (String privilege : List.of("INSERT", "DELETE")) {
            assertThat(hasTablePrivilege("public.coupons", privilege)).isFalse();
        }
        assertThat(hasTablePrivilege("public.carts", "DELETE")).isFalse();

        for (String seq : List.of("products_id_seq", "coupons_id_seq")) {
            assertThat(hasSequencePrivilege("public." + seq, "USAGE"))
                    .as("shop_app не должен иметь USAGE на %s", seq)
                    .isFalse();
        }
        for (String seq : List.of("users_id_seq", "carts_id_seq", "orders_id_seq")) {
            assertThat(hasSequencePrivilege("public." + seq, "UPDATE"))
                    .as("shop_app не должен иметь UPDATE (setval) на %s", seq)
                    .isFalse();
        }

        assertThat(adminJdbc.sql("SELECT rolsuper OR rolcreatedb OR rolcreaterole FROM pg_roles WHERE rolname = 'shop_migrator'")
                .query(Boolean.class).single()).isFalse();
    }

    private boolean hasTablePrivilege(String table, String privilege) {
        return Boolean.TRUE.equals(adminJdbc.sql("SELECT has_table_privilege('shop_app', :table, :privilege)")
                .param("table", table)
                .param("privilege", privilege)
                .query(Boolean.class)
                .single());
    }

    private boolean hasSequencePrivilege(String sequence, String privilege) {
        return Boolean.TRUE.equals(adminJdbc.sql("SELECT has_sequence_privilege('shop_app', :sequence, :privilege)")
                .param("sequence", sequence)
                .param("privilege", privilege)
                .query(Boolean.class)
                .single());
    }
}

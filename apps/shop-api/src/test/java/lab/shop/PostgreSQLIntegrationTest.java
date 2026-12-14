package lab.shop;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

@SpringBootTest
@TestPropertySource(properties = {
        "spring.autoconfigure.exclude=",
        "spring.flyway.enabled=true"
})
@Transactional
public abstract class PostgreSQLIntegrationTest {

    private static final String SHOP_APP_PASSWORD = "shop-app-test";
    private static final String SHOP_MIGRATION_PASSWORD = "shop-migration-test";

    protected static final PostgreSQLContainer POSTGRES;

    static {
        POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
                .withDatabaseName("postgres")
                .withUsername("lab_admin")
                .withPassword("postgres-test")
                .withEnv("LAB_SHOP_DB_PASSWORD", SHOP_APP_PASSWORD)
                .withEnv("LAB_SHOP_MIGRATION_PASSWORD", SHOP_MIGRATION_PASSWORD)
                .withCopyFileToContainer(
                        MountableFile.forClasspathResource("db/shop-init/bootstrap.sql"),
                        "/docker-entrypoint-initdb.d/20-databases.sql")
                .withCopyFileToContainer(
                        MountableFile.forClasspathResource("db/shop-init/roles.sql"),
                        "/docker-entrypoint-initdb.d/30-shop-roles.sql");

        POSTGRES.start();
    }

    protected JdbcClient adminJdbc;

    @Autowired
    void initAdminJdbc(@Value("${spring.datasource.url}") String datasourceUrl) {
        this.adminJdbc = JdbcClient.create(
                new DriverManagerDataSource(datasourceUrl, POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    @DynamicPropertySource
    static void jdbcProperties(DynamicPropertyRegistry registry) {
        registry.add("POSTGRES_HOST", POSTGRES::getHost);
        registry.add("POSTGRES_PORT", () -> POSTGRES.getMappedPort(5432));
        registry.add("LAB_SHOP_DB_PASSWORD", () -> SHOP_APP_PASSWORD);
        registry.add("LAB_SHOP_MIGRATION_PASSWORD", () -> SHOP_MIGRATION_PASSWORD);
    }
}

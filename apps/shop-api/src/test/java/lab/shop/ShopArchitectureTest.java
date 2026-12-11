package lab.shop;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

@DisplayName("Архитектурные границы слоёв shop-api")
class ShopArchitectureTest {

    private static final JavaClasses SHOP_CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("lab.shop");

    @Test
    @DisplayName("Пакет lab.shop.secured не зависит от lab.shop.vulnerable")
    void securedDoesNotDependOnVulnerable() {
        noClasses()
                .that().resideInAPackage("lab.shop.secured..")
                .should().dependOnClassesThat().resideInAPackage("lab.shop.vulnerable..")
                .check(SHOP_CLASSES);
    }

    @Test
    @DisplayName("Пакет lab.shop.vulnerable не зависит от lab.shop.secured")
    void vulnerableDoesNotDependOnSecured() {
        noClasses()
                .that().resideInAPackage("lab.shop.vulnerable..")
                .should().dependOnClassesThat().resideInAPackage("lab.shop.secured..")
                .check(SHOP_CLASSES);
    }

    @Test
    @DisplayName("Пакет lab.shop.api не зависит от реализаций режимов (secured и vulnerable)")
    void apiDoesNotDependOnModeImplementations() {
        noClasses()
                .that().resideInAPackage("lab.shop.api..")
                .should().dependOnClassesThat().resideInAnyPackage("lab.shop.secured..", "lab.shop.vulnerable..")
                .check(SHOP_CLASSES);
    }

    @Test
    @DisplayName("Пакет lab.shop.application не зависит от реализаций режимов (secured и vulnerable)")
    void applicationDoesNotDependOnModeImplementations() {
        noClasses()
                .that().resideInAPackage("lab.shop.application..")
                .should().dependOnClassesThat().resideInAnyPackage("lab.shop.secured..", "lab.shop.vulnerable..")
                .check(SHOP_CLASSES);
    }
}

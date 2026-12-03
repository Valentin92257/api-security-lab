package lab.shop.runtime;

import lab.contracts.runtime.model.RunSetup;
import org.springframework.test.context.ActiveProfiles;

@ActiveProfiles(value = "vulnerable", inheritProfiles = false)
class VulnerableRuntimeApiControllerTest extends RuntimeApiControllerTest {

    @Override
    protected RunSetup.ModeEnum expectedMode() {
        return RunSetup.ModeEnum.VULNERABLE;
    }
}

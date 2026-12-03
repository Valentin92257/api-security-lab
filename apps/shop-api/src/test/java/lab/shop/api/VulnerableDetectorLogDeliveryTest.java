package lab.shop.api;

import lab.contracts.runtime.model.RunSetup;
import org.springframework.test.context.ActiveProfiles;

@ActiveProfiles(value = "vulnerable", inheritProfiles = false)
class VulnerableDetectorLogDeliveryTest extends DetectorLogDeliveryTest {

    @Override
    protected RunSetup.ModeEnum mode() {
        return RunSetup.ModeEnum.VULNERABLE;
    }
}

package lab.control.http;

import java.util.regex.Pattern;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OperatorUiController {
    private static final String HOME = "/";
    private static final String INDEX = "/index.html";
    private static final String LEARN = "/learn";
    private static final String START = "/new";
    private static final String ICON = "/ui/lab-mark.png";
    private static final String TRIAL = "/trials/{trialId}";
    private static final String REPORT = TRIAL + "/report";
    private static final String INCIDENTS = TRIAL + "/incidents";
    private static final String INCIDENT = INCIDENTS + "/{incidentId}";
    private static final Pattern UI_ASSET = Pattern.compile("/ui/[a-z-]+\\.(css|js|woff2)");
    private static final String UUID_SEGMENT = "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";
    private static final Pattern TRIAL_PAGE = Pattern.compile("/trials/" + UUID_SEGMENT + "(?:/report|/incidents(?:/" + UUID_SEGMENT + ")?)?");
    private static final Resource SHELL = new ClassPathResource("static/index.html");

    static boolean isPublicRead(String method, String path) {
        if (!HttpMethod.GET.matches(method) && !HttpMethod.HEAD.matches(method)) {
            return false;
        }
        return path.equals(HOME) || path.equals(INDEX) || path.equals(LEARN) || path.equals(START) || path.equals(ICON)
                || TRIAL_PAGE.matcher(path).matches() || UI_ASSET.matcher(path).matches();
    }

    @GetMapping(value = {HOME, INDEX, LEARN, START, TRIAL, REPORT, INCIDENTS, INCIDENT}, produces = MediaType.TEXT_HTML_VALUE)
    ResponseEntity<Resource> shell() {
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_HTML)
                .cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy",
                        "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; font-src 'self'; connect-src 'self'; "
                                + "frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
                .header("Referrer-Policy", "no-referrer")
                .body(SHELL);
    }
}

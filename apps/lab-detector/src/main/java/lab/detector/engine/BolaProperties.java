package lab.detector.engine;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "lab.detector.bola", ignoreUnknownFields = false)
record BolaProperties(List<Resource> resources) {
    BolaProperties {
        resources = resources == null ? List.of() : List.copyOf(resources);
    }

    record Resource(String route, boolean checkSelfAccess, boolean checkSuccessfulEnumeration) {
        Resource {
            if (route == null || !route.matches("/(?:[^/{}?#\\s]+/)*\\{id\\}")) {
                throw new IllegalArgumentException("Expected a BOLA route ending in /{id}: " + route);
            }
            if (checkSelfAccess == checkSuccessfulEnumeration) {
                throw new IllegalArgumentException("Enable exactly one BOLA check for " + route);
            }
        }
    }

    Map<String, Resource> byRoute() {
        var routes = new HashMap<String, Resource>();
        for (Resource resource : resources) {
            if (routes.put(resource.route(), resource) != null) {
                throw new IllegalArgumentException("Duplicate BOLA route: " + resource.route());
            }
        }
        return Map.copyOf(routes);
    }
}

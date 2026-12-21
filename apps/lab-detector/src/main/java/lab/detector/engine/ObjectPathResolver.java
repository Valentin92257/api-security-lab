package lab.detector.engine;

import java.util.regex.Pattern;

/** Both producers supply the raw path, even when the route template is unknown. */
final class ObjectPathResolver {
    private static final long MAX_OBJECT_ID = 9_007_199_254_740_991L;
    private static final Pattern ID = Pattern.compile("0*([1-9][0-9]{0,15})");

    record ObjectReference(String route, long id) {}

    static ObjectReference resolve(String path) {
        int query = path.indexOf('?');
        int end = query < 0 ? path.length() : query;
        int start = path.lastIndexOf('/', end - 1) + 1;
        var id = ID.matcher(path).region(start, end);
        if (!path.startsWith("/") || !id.matches()) {
            return null;
        }
        long value = Long.parseLong(id.group(1));
        if (value > MAX_OBJECT_ID) {
            return null;
        }
        return new ObjectReference(path.substring(0, start) + "{id}", value);
    }

    private ObjectPathResolver() {
    }
}

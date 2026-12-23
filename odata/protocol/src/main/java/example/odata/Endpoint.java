package example.odata;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

final class Endpoint
{
    private Endpoint() {}

    static void check(URI uri, boolean allowHttp, boolean queryAllowed)
    {
        if (uri == null || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null ||
                (!queryAllowed && uri.getRawQuery() != null) ||
                !("https".equalsIgnoreCase(uri.getScheme()) ||
                        (allowHttp && "http".equalsIgnoreCase(uri.getScheme())))) {
            throw new IllegalArgumentException("Invalid OData endpoint or transport");
        }
    }

    static URI directory(URI root)
    {
        return root.toASCIIString().endsWith("/") ? root : URI.create(root.toASCIIString() + "/");
    }

    static URI continuation(URI collection, URI current, String next, boolean allowHttp)
    {
        URI reference = URI.create(next);
        // URI.resolve handles a query-only reference as a directory on some JDKs.
        URI destination = next.startsWith("?")
                ? URI.create(current.toASCIIString().split("\\?", 2)[0] + next)
                : current.resolve(reference);
        check(destination, allowHttp, true);
        if (!collection.getScheme().equalsIgnoreCase(destination.getScheme()) ||
                !collection.getHost().equalsIgnoreCase(destination.getHost()) ||
                port(collection) != port(destination) ||
                !safePath(collection.getRawPath()).equals(safePath(destination.getRawPath()))) {
            throw new IllegalArgumentException("OData continuation outside the collection endpoint");
        }
        return destination;
    }

    private static String safePath(String raw)
    {
        String path = URI.create("https://placeholder" + raw).getPath();
        String lower = raw.toLowerCase(Locale.ROOT);
        if (path.contains("\\") || lower.contains("%2f") ||
                java.util.Arrays.stream(path.split("/")).anyMatch(segment -> segment.equals(".") || segment.equals(".."))) {
            throw new IllegalArgumentException("Invalid OData continuation path");
        }
        return path;
    }

    private static int port(URI uri)
    {
        return uri.getPort() >= 0 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
    }

    static String encode(String value)
    {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20").replace("*", "%2A");
    }
}

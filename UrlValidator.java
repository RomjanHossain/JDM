

import java.net.URI;
import java.net.URISyntaxException;

/** Validates and normalises user-supplied download URLs. */
public final class UrlValidator {
    private UrlValidator() {}

    public static URI validate(String raw) throws InvalidUrlException {
        if (raw == null || raw.isBlank()) {
            throw new InvalidUrlException(raw, "URL is empty");
        }
        String value = raw.trim();
        if (value.chars().anyMatch(Character::isWhitespace)) {
            throw new InvalidUrlException(raw, "URL contains whitespace");
        }

        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            throw new InvalidUrlException(raw, "malformed URI: " + e.getReason());
        }

        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new InvalidUrlException(raw, "only http and https URLs are supported");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new InvalidUrlException(raw, "URL has no host");
        }
        if (uri.getPort() < -1 || uri.getPort() > 65535) {
            throw new InvalidUrlException(raw, "invalid port");
        }
        return uri;
    }

    public static boolean isValid(String raw) {
        try {
            validate(raw);
            return true;
        } catch (InvalidUrlException e) {
            return false;
        }
    }
}

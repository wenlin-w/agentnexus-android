package io.github.wenlin_w.agentnexus;

/**
 * AN-129: what the WebView does with a navigation, kept free of Android types
 * so it can be tested on a plain JVM (scripts/test-webviewnav.sh).
 */
final class WebViewNav {
    static final int KEEP = 0;      // load it in the WebView
    static final int EXTERNAL = 1;  // open it in the browser / another app

    private WebViewNav() {}

    /** The URL's scheme in lower case; "" when it has none. */
    static String scheme(String url) {
        int i = url.indexOf(':');
        if (i <= 0) return "";
        for (int j = 0; j < i; j++) {
            char c = url.charAt(j);
            boolean letter = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
            if (!letter && !(j > 0 && ((c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.'))) return "";
        }
        return url.substring(0, i).toLowerCase();
    }

    /** The URL's path ("/v1/oidc/login"), without query or fragment; "" if it has none. */
    static String path(String url) {
        int start = 0;
        int a = url.indexOf("://");
        if (a >= 0) { // skip the authority
            int s = a + 3;
            int slash = url.indexOf('/', s), q = url.indexOf('?', s), h = url.indexOf('#', s);
            int e = url.length();
            if (q >= 0 && q < e) e = q;
            if (h >= 0 && h < e) e = h;
            if (slash < 0 || slash > e) return "";
            start = slash;
        }
        int end = url.length();
        int q = url.indexOf('?', start), h = url.indexOf('#', start);
        if (q >= 0 && q < end) end = q;
        if (h >= 0 && h < end) end = h;
        return url.substring(start, end);
    }

    /** A server page that belongs to the OIDC sign-in flow: /v1/oidc/… */
    static boolean oidcPage(String url) {
        return path(url).startsWith("/v1/oidc/");
    }

    /**
     * KEEP or EXTERNAL for a navigation to url. onServer: the URL's origin is
     * the AgentNexus server (Nexus.normalize(url).equals(server)).
     *
     * Our pages always stay inside. Anything that is not http(s) (mailto:,
     * intent:, an app's own links) goes outside. Another site opens in the
     * browser once the user is logged in — except while signing in: with
     * nobody logged in yet, or after a /v1/oidc/… page started the OIDC flow,
     * the provider's pages stay inside (and during the flow the frames they
     * load too, e.g. a captcha), so that the callback's session cookie lands
     * in this WebView, where the app and its notification service read it.
     * An external browser would keep the cookie to itself.
     */
    static int decide(String url, boolean forMainFrame, boolean onServer, boolean loggedIn, boolean sso) {
        String sc = scheme(url);
        if (!sc.equals("http") && !sc.equals("https")) return EXTERNAL;
        if (onServer) return KEEP;
        if (forMainFrame) return !loggedIn || sso ? KEEP : EXTERNAL;
        return sso ? KEEP : EXTERNAL;
    }
}

package io.github.wenlin_w.agentnexus;

/** Plain-JVM checks of WebViewNav (AN-129): scripts/test-webviewnav.sh */
public class WebViewNavTest {
    static int failed = 0;

    static void check(String what, Object got, Object want) {
        if (String.valueOf(got).equals(String.valueOf(want))) System.out.println("ok   " + what);
        else { failed++; System.out.println("FAIL " + what + ": got " + got + ", want " + want); }
    }

    public static void main(String[] args) {
        // scheme and path
        check("scheme https", WebViewNav.scheme("https://sso.xiaoyu.ai/login"), "https");
        check("scheme HTTPS upper", WebViewNav.scheme("HTTPS://sso.xiaoyu.ai/login"), "https");
        check("scheme mailto", WebViewNav.scheme("mailto:a@b.c"), "mailto");
        check("scheme none", WebViewNav.scheme("/v1/oidc/login"), "");
        check("scheme empty", WebViewNav.scheme(""), "");
        check("path with query", WebViewNav.path("https://nexus.example.com/v1/oidc/callback?code=1&state=2"), "/v1/oidc/callback");
        check("path with fragment", WebViewNav.path("https://nexus.example.com/v1/oidc/login#frag"), "/v1/oidc/login");
        check("path root", WebViewNav.path("https://nexus.example.com/"), "/");
        check("path none", WebViewNav.path("https://nexus.example.com"), "");
        check("path none with query", WebViewNav.path("https://nexus.example.com?totp=1"), "");
        check("path port", WebViewNav.path("http://localhost:8080/v1/oidc/login"), "/v1/oidc/login");

        // which server pages are the sign-in flow
        check("oidc login", WebViewNav.oidcPage("https://nexus.example.com/v1/oidc/login"), true);
        check("oidc callback", WebViewNav.oidcPage("https://nexus.example.com/v1/oidc/callback?code=c&state=s"), true);
        check("home ends it", WebViewNav.oidcPage("https://nexus.example.com/"), false);
        check("totp page ends it", WebViewNav.oidcPage("https://nexus.example.com/?totp=1"), false);
        check("similar path is not oidc", WebViewNav.oidcPage("https://nexus.example.com/v1/oidcx"), false);

        // not logged in: the provider's pages stay in the WebView
        check("not logged in -> IdP stays in", WebViewNav.decide("https://sso.xiaoyu.ai/login", true, false, false, false), WebViewNav.KEEP);
        check("not logged in -> server stays in", WebViewNav.decide("https://nexus.example.com/", true, true, false, false), WebViewNav.KEEP);
        check("not logged in -> mailto outside", WebViewNav.decide("mailto:a@b.c", true, false, false, false), WebViewNav.EXTERNAL);
        check("not logged in -> custom scheme during SSO outside", WebViewNav.decide("feishu://auth", true, false, false, true), WebViewNav.EXTERNAL);
        check("not logged in -> external iframe outside (as before)", WebViewNav.decide("https://ads.example.com/f", false, false, false, false), WebViewNav.EXTERNAL);

        // logged in: other sites open in the browser, as before
        check("logged in -> external link in browser", WebViewNav.decide("https://github.com/wenlin-w", true, false, true, false), WebViewNav.EXTERNAL);
        check("logged in -> external iframe in browser (as before)", WebViewNav.decide("https://ads.example.com/f", false, false, true, false), WebViewNav.EXTERNAL);
        check("logged in -> server stays in", WebViewNav.decide("https://nexus.example.com/s/1", true, true, true, false), WebViewNav.KEEP);

        // a stale cookie: session expired, the login page starts the flow again
        check("stale cookie, /v1/oidc/login starts SSO", WebViewNav.decide("https://nexus.example.com/v1/oidc/login", true, true, true, false), WebViewNav.KEEP);
        check("stale cookie, SSO started -> IdP stays in", WebViewNav.decide("https://sso.xiaoyu.ai/login", true, false, true, true), WebViewNav.KEEP);
        check("SSO -> captcha frame stays in", WebViewNav.decide("https://captcha.example.com/frame", false, false, true, true), WebViewNav.KEEP);
        check("SSO -> callback (server) stays in", WebViewNav.decide("https://nexus.example.com/v1/oidc/callback?code=c&state=s", true, true, true, true), WebViewNav.KEEP);
        check("SSO -> another provider domain stays in", WebViewNav.decide("https://login.live.com/x", true, false, true, true), WebViewNav.KEEP);

        // the whole flow, as MainActivity tracks ssoInProgress
        boolean loggedIn = false, sso = false;
        String[] hops = {
            "https://nexus.example.com/v1/oidc/login",
            "https://sso.xiaoyu.ai/oauth2/authorize?client_id=x",
            "https://sso.xiaoyu.ai/login?continue=1",
            "https://nexus.example.com/v1/oidc/callback?code=c&state=s",
            "https://nexus.example.com/",
        };
        int[] want = {WebViewNav.KEEP, WebViewNav.KEEP, WebViewNav.KEEP, WebViewNav.KEEP, WebViewNav.KEEP};
        for (int i = 0; i < hops.length; i++) {
            boolean onServer = hops[i].startsWith("https://nexus.example.com");
            int how = WebViewNav.decide(hops[i], true, onServer, loggedIn, sso);
            check("flow hop " + i + " " + hops[i], how, want[i]);
            if (onServer) { sso = WebViewNav.oidcPage(hops[i]); if (!sso && hops[i].endsWith("/")) loggedIn = true; }
            else if (how == WebViewNav.KEEP) sso = true;
        }
        check("flow ended on the server page", sso, false);
        check("flow logged in", loggedIn, true);
        check("after flow, external link in browser", WebViewNav.decide("https://github.com/", true, false, loggedIn, sso), WebViewNav.EXTERNAL);

        if (failed > 0) { System.out.println(failed + " FAILED"); System.exit(1); }
        System.out.println("all WebViewNav checks passed");
    }
}

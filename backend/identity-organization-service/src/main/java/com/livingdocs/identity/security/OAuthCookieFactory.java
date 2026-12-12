package com.livingdocs.identity.security;

import com.livingdocs.identity.exception.OAuthException;

import jakarta.servlet.http.*;

import org.springframework.http.ResponseCookie;

public final class OAuthCookieFactory {
    private OAuthCookieFactory() {}

    public static String read(HttpServletRequest req, String name) {
        String value = null;
        if (req.getCookies() != null)
            for (var c : req.getCookies())
                if (name.equals(c.getName())) {
                    if (value != null) throw OAuthException.invalid();
                    value = c.getValue();
                }
        return value;
    }

    public static void issue(HttpServletResponse res, String browser, String csrf) {
        res.addHeader("Set-Cookie", cookie("__Secure-ld-oauth", browser, true, 600));
        res.addHeader("Set-Cookie", cookie("ld_oauth_csrf", csrf, false, 600));
    }

    public static void clear(HttpServletResponse res) {
        res.addHeader("Set-Cookie", cookie("__Secure-ld-oauth", "", true, 0));
        res.addHeader("Set-Cookie", cookie("ld_oauth_csrf", "", false, 0));
    }

    private static String cookie(String name, String value, boolean http, long age) {
        return ResponseCookie.from(name, value)
                .secure(true)
                .httpOnly(http)
                .sameSite(http ? "Lax" : "Strict")
                .path(http ? "/api/v1/auth" : "/")
                .maxAge(age)
                .build()
                .toString();
    }
}

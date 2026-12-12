package com.livingdocs.identity.model;

/** Only authenticated provider claims cross this internal boundary; never client JSON. */
public record ExternalPrincipal(
        String provider, String issuer, String subject, String email, boolean verified) {}

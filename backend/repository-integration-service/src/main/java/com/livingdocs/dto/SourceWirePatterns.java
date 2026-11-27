package com.livingdocs.dto;

public final class SourceWirePatterns {
    public static final String UUID = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$";
    public static final String SHA = "^(?!0{40}$)[0-9a-fA-F]{40}$";

    private SourceWirePatterns() {}
}

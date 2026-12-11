package com.livingdocs.webhook;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

public final class C1Identity {
    private C1Identity() {}
    public static String fingerprint(UUID tenant,UUID workspace,UUID repository,String mode,String kind,String ref,String comparison,String base,String head) {
        return hash(Arrays.asList(tenant.toString(),workspace.toString(),repository.toString(),mode,kind,ref,comparison,base,head));
    }
    public static String occurrence(UUID tenant,UUID workspace,UUID repository,String mode,String kind,String ref,String comparison,String base,String head,long generation) {
        if (generation<=0) throw new IllegalArgumentException("Authoritative generation required");
        return hash(Arrays.asList(tenant.toString(),workspace.toString(),repository.toString(),mode,kind,ref,comparison,base,head,generation));
    }
    public static String partition(UUID tenant,UUID workspace,UUID repository,String kind,String ref) {
        return "v1:"+hash(List.of(tenant.toString(),workspace.toString(),repository.toString(),kind,ref));
    }
    private static String hash(List<?> values) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new JsonMapper().writeValueAsString(values).getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}

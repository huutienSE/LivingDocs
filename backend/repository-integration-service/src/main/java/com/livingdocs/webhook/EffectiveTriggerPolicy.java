package com.livingdocs.webhook;

import java.util.*;

/** LD-DEC-026: guardrails constrain repo > workspace > platform defaults. */
public record EffectiveTriggerPolicy(long revision, boolean prVerification, boolean prAutomation,
                                     boolean commitAutomation, boolean mergeAutomation) {
    public static EffectiveTriggerPolicy resolve(long revision, Map<String,Object> platform,
                                                  Map<String,Object> workspace, Map<String,Object> repository) {
        if (revision<=0 || !"MANDATORY".equals(platform.get("prVerification")))
            throw new IllegalArgumentException("Policy baseline unavailable");
        Map<String,Boolean> effective = new HashMap<>();
        for (String flag : List.of("prAutomation","commitAutomation","mergeAutomation")) {
            if (!(platform.get(flag) instanceof Boolean)) throw new IllegalArgumentException("Invalid policy baseline");
            boolean value = (Boolean)platform.get(flag);
            for (var layer : List.of(workspace,repository)) {
                if (layer.containsKey(flag)) {
                    if (!(layer.get(flag) instanceof Boolean)) throw new IllegalArgumentException("Invalid policy override");
                    value = (Boolean)layer.get(flag);
                }
                if (layer.containsKey("prVerification") && !"MANDATORY".equals(layer.get("prVerification")))
                    throw new IllegalArgumentException("PR verification is mandatory");
            }
            Object guardrails = platform.get("guardrails");
            if (guardrails != null) {
                if (!(guardrails instanceof Map<?,?> guards)) throw new IllegalArgumentException("Invalid guardrail");
                if (guards.containsKey(flag)) {
                    if (!(guards.get(flag) instanceof Boolean)) throw new IllegalArgumentException("Invalid guardrail");
                    value = value && (Boolean)guards.get(flag);
                }
            }
            effective.put(flag,value);
        }
        return new EffectiveTriggerPolicy(revision,true,effective.get("prAutomation"),effective.get("commitAutomation"),effective.get("mergeAutomation"));
    }
}

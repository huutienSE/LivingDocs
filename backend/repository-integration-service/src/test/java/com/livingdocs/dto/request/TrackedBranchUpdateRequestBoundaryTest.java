package com.livingdocs.dto.request;

import com.livingdocs.model.TargetKind;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class TrackedBranchUpdateRequestBoundaryTest {
    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Validator VALIDATOR = FACTORY.getValidator();

    @AfterAll
    static void closeFactory() {
        FACTORY.close();
    }

    private static boolean valid(List<String> branches) {
        var request = new TrackedBranchUpdateRequest();
        request.setExpectedConfigRevision("v1:1:1");
        request.setTrackedBranches(branches);
        return VALIDATOR.validate(request).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {10, 11, 12, 13, 14, 262, 510, 511, 512, 513, 514})
    void refLengthIncludesPrefix(int length) {
        String prefix = "refs/heads/";
        String ref = (prefix + "x".repeat(length)).substring(0, length);
        boolean accepted = length >= 12 && length <= 512;
        assertEquals(accepted, valid(List.of(ref)));
        assertEquals(accepted, TargetKind.BRANCH.isValidRef(ref));
        // Below the prefix length, the pattern can also fail. Check the size rule independently.
        var violations = VALIDATOR.validateValue(TrackedBranchUpdateRequest.class, "trackedBranches", List.of(ref));
        assertEquals(!accepted, violations.stream().anyMatch(v ->
                v.getConstraintDescriptor().getAnnotation() instanceof jakarta.validation.constraints.Size));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 50, 98, 99, 100, 101, 102})
    void numberOfDistinctRefs(int count) {
        var refs = IntStream.range(0, count).mapToObj(i -> "refs/heads/topic-" + i).toList();
        assertEquals(count <= 100, valid(refs));
    }

    @Test
    void invalidShapesAreSeparateFromCardinality() {
        assertFalse(valid(null));
        assertFalse(valid(Collections.singletonList(null)));
        assertFalse(valid(List.of("refs/tags/not-a-branch")));
        assertFalse(TargetKind.BRANCH.isValidRef("refs/heads/bad..name"));
    }
}

package com.livingdocs.document;

import com.livingdocs.document.model.*;
import com.livingdocs.document.security.ReviewCommentWritePolicy;
import com.livingdocs.document.exception.InvalidReviewTransitionException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ReviewCommentWritePolicyTest {
    @Test void feedbackAcceptsOnlyStaffReviewAcrossEveryStateAndStage() {
        var id=UUID.randomUUID();
        for(var state:DocumentState.values())for(var stage:ReviewStage.values()){
            var version=new DocumentVersion(id,id,id,id,null,null,state,stage,7);
            if(state==DocumentState.IN_REVIEW && stage==ReviewStage.STAFF_REVIEW)
                assertThatCode(()->ReviewCommentWritePolicy.requireReview(version)).doesNotThrowAnyException();
            else assertThatThrownBy(()->ReviewCommentWritePolicy.requireReview(version)).isInstanceOf(InvalidReviewTransitionException.class);
        }
        assertThatThrownBy(()->ReviewCommentWritePolicy.requireReview(new DocumentVersion(id,id,id,id,null,null,DocumentState.IN_REVIEW,null,7)))
                .isInstanceOf(InvalidReviewTransitionException.class);
    }
}

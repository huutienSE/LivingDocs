package com.livingdocs.document.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.livingdocs.document.model.ApprovalQueueItem;
import com.livingdocs.document.model.ApprovalQueuePage;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.ReviewStage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Page totals for API-122 (boundary values of total/size). */
class ApprovalQueuePageTest {

    @ParameterizedTest(name = "total={0}, size={1} -> {2} pages")
    @CsvSource({"0,20,0", "1,20,1", "20,20,1", "21,20,2", "3,2,2", "4,2,2", "100,1,100"})
    void totalPagesRoundsUpAndIsZeroForAnEmptyQueue(long total, int size, int expectedPages) {
        var page = ApprovalQueuePage.of(List.of(), 0, size, total);
        assertThat(page.totalPages()).isEqualTo(expectedPages);
        assertThat(page.totalElements()).isEqualTo(total);
        assertThat(page.size()).isEqualTo(size);
    }

    @Test
    void itemsAreCopiedAndCannotBeChangedAfterwards() {
        var item = new ApprovalQueueItem(UUID.randomUUID(), UUID.randomUUID(), "Doc", 1, UUID.randomUUID(), null,
                "sha", 2, DocumentState.IN_REVIEW, ReviewStage.MANAGER_APPROVAL, Instant.now());
        var source = new ArrayList<>(List.of(item));
        var page = ApprovalQueuePage.of(source, 0, 20, 1);

        source.clear();

        assertThat(page.items()).containsExactly(item);
        assertThatThrownBy(() -> page.items().add(item)).isInstanceOf(UnsupportedOperationException.class);
    }
}

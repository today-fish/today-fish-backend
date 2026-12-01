package com.todayfish.backend.collection.orchestration;

import com.todayfish.backend.collection.model.JobDefinition;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CollectionExecutionPlanTest {

    @Test
    void 입력_목록을_나중에_수정해도_실행_계획은_변하지_않는다() {
        List<String> targetKeys = new ArrayList<>(List.of("key-1"));
        List<JobDefinition> definitions = new ArrayList<>(List.of(JobDefinition.AT_PUBLIC_API));
        CollectionExecutionPlan plan = new CollectionExecutionPlan(targetKeys, definitions);

        targetKeys.add("key-2");
        definitions.add(JobDefinition.KMI_PUBLIC_API);

        assertEquals(List.of("key-1"), plan.targetInsightKeys());
        assertEquals(List.of(JobDefinition.AT_PUBLIC_API), plan.definitions());
    }

    @Test
    void 실행_계획에서_반환한_목록은_수정할_수_없다() {
        CollectionExecutionPlan plan = new CollectionExecutionPlan(
                List.of("key-1"), List.of(JobDefinition.AT_PUBLIC_API));

        assertThrows(UnsupportedOperationException.class,
                () -> plan.targetInsightKeys().add("key-2"));
        assertThrows(UnsupportedOperationException.class,
                () -> plan.definitions().add(JobDefinition.KMI_PUBLIC_API));
        assertEquals(List.of("key-1"), plan.targetInsightKeys());
        assertEquals(List.of(JobDefinition.AT_PUBLIC_API), plan.definitions());
    }

    @Test
    void 빈_게시_대상이나_Job_목록은_거부한다() {
        assertThrows(IllegalArgumentException.class,
                () -> new CollectionExecutionPlan(List.of(), List.of(JobDefinition.AT_PUBLIC_API)));
        assertThrows(IllegalArgumentException.class,
                () -> new CollectionExecutionPlan(List.of("key-1"), List.of()));
    }

    @Test
    void 목록이나_목록_요소가_null이면_거부한다() {
        assertThrows(NullPointerException.class,
                () -> new CollectionExecutionPlan(null, List.of(JobDefinition.AT_PUBLIC_API)));
        assertThrows(NullPointerException.class,
                () -> new CollectionExecutionPlan(List.of("key-1"), null));
        assertThrows(NullPointerException.class,
                () -> new CollectionExecutionPlan(Arrays.asList("key-1", null),
                        List.of(JobDefinition.AT_PUBLIC_API)));
        assertThrows(NullPointerException.class,
                () -> new CollectionExecutionPlan(List.of("key-1"),
                        Arrays.asList(JobDefinition.AT_PUBLIC_API, null)));
    }
}

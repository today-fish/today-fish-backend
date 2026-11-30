package com.todayfish.backend.collection.model;

import com.todayfish.backend.collection.publicapi.model.Dataset;
import com.todayfish.backend.collection.publicapi.model.Provider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.*;

class JobDefinitionTest {

    @Test
    void AT_공공_API_작업_정의가_올바르다() {
        JobDefinition definition = JobDefinition.AT_PUBLIC_API;

        assertAll(
                () -> assertEquals(
                        CollectionType.PUBLIC_API,
                        definition.getCollectionType()
                ),
                () -> assertEquals(
                        Provider.AT,
                        definition.getProvider()
                ),
                () -> assertEquals(
                        Dataset.AT,
                        definition.getDataset()
                ),
                () -> assertEquals(
                        CollectionScope.DATASET_ALL,
                        definition.getScope()
                )
        );
    }

    @Test
    void KMI_공공_API_작업_정의가_올바르다() {
        JobDefinition definition = JobDefinition.KMI_PUBLIC_API;

        assertAll(
                () -> assertEquals(
                        CollectionType.PUBLIC_API,
                        definition.getCollectionType()
                ),
                () -> assertEquals(
                        Provider.KMI,
                        definition.getProvider()
                ),
                () -> assertEquals(
                        Dataset.KMI,
                        definition.getDataset()
                ),
                () -> assertEquals(
                        CollectionScope.DATASET_ALL,
                        definition.getScope()
                )
        );
    }

    @ParameterizedTest
    @EnumSource(JobDefinition.class)
    void 모든_작업_정의의_제공기관은_데이터셋의_제공기관과_같다(
            JobDefinition definition
    ) {
        assertEquals(definition.getDataset().provider(), definition.getProvider());
    }
}

package com.todayfish.backend.collection.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum JobDefinition {
    AT_PUBLIC_API(
            CollectionType.PUBLIC_API,
            Provider.AT,
            Dataset.AT,
            CollectionScope.DATASET_ALL
    ),
    KMI_PUBLIC_API(
            CollectionType.PUBLIC_API,
            Provider.KMI,
            Dataset.KMI,
            CollectionScope.DATASET_ALL
    );

    private final CollectionType collectionType;
    private final Provider provider;
    private final Dataset dataset;
    private final CollectionScope scope;

}

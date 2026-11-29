package com.john.campus.search;

import com.john.campus.entity.FileInfo;
import com.john.campus.service.FileAvailabilityService;
import com.john.campus.service.FileStorageService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class DocumentTextExtractorTest {
    @Test
    void rejectsUnavailableFileBeforeOpeningStorage() {
        FileStorageService storage = mock(FileStorageService.class);
        FileAvailabilityService availability = mock(FileAvailabilityService.class);
        DocumentTextExtractor extractor = new DocumentTextExtractor("http://localhost:1", storage, availability);
        FileInfo file = new FileInfo();
        file.setFileExt("pdf");
        file.setFileSize(100L);
        var unavailable = new IllegalStateException("fixture unavailable");
        doThrow(unavailable).when(availability).requireAvailable(file);

        assertThatThrownBy(() -> extractor.extract(file)).isSameAs(unavailable);
        verifyNoInteractions(storage);
    }
}

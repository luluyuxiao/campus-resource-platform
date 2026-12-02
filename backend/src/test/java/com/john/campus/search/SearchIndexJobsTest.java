package com.john.campus.search;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.john.campus.entity.FileInfo;
import com.john.campus.entity.Resource;
import com.john.campus.enums.ResourceVisibility;
import com.john.campus.mapper.FileInfoMapper;
import com.john.campus.mapper.ResourceMapper;
import com.john.campus.mapper.SearchIndexMapper;
import com.john.campus.mapper.SearchIndexMapper.Job;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;

class SearchIndexJobsTest {
    private static final String GENERATION = "search-test-generation";
    private static final String CURRENT_ATTEMPT = "00000000-0000-0000-0000-000000000002";
    private final SearchIndexMapper jobs = mock(SearchIndexMapper.class);
    private final ResourceMapper resources = mock(ResourceMapper.class);
    private final FileInfoMapper files = mock(FileInfoMapper.class);
    private final DocumentTextExtractor extractor = mock(DocumentTextExtractor.class);
    private final ElasticsearchIndex index = mock(ElasticsearchIndex.class);
    private final ObjectProvider<SearchIndexRabbit> rabbit = mock();
    private final SearchIndexJobs consumer = new SearchIndexJobs(jobs, resources, files, extractor, index, rabbit,
            mock(SearchIndexGeneration.class));

    @BeforeEach
    void stubGeneration() {
        when(jobs.generation()).thenReturn(GENERATION);
    }

    @Test
    void shouldIgnoreAnOlderDeliveryAndAnAlreadyAppliedDelivery() {
        when(jobs.find(13L)).thenReturn(new Job(13, 6, 6L, 1, CURRENT_ATTEMPT));

        consumer.consume(13, 5, CURRENT_ATTEMPT);
        consumer.consume(13, 6, CURRENT_ATTEMPT);

        verifyNoInteractions(resources, files, extractor, index);
        verify(jobs, never()).complete(13, 5, GENERATION, CURRENT_ATTEMPT);
        verify(jobs, never()).complete(13, 6, GENERATION, CURRENT_ATTEMPT);
    }

    @Test
    void shouldIgnoreOldAttemptTokenForTheCurrentResourceRevision() {
        String superseded = "00000000-0000-0000-0000-000000000001";
        when(jobs.find(13L)).thenReturn(new Job(13, 6, null, 2, CURRENT_ATTEMPT));

        consumer.consume(13, 6, superseded);

        verifyNoInteractions(resources, files, extractor, index);
        verify(jobs, never()).complete(13, 6, GENERATION, superseded);
    }

    @Test
    void redispatchShouldReuseTheTokenForMessagesThatAreStillQueued() {
        Job waiting = new Job(13, 6, null, 1, CURRENT_ATTEMPT);
        SearchIndexRabbit publisher = mock(SearchIndexRabbit.class);
        when(index.indexUuid()).thenReturn(GENERATION);
        when(jobs.due()).thenReturn(List.of(waiting));
        when(jobs.claim(waiting, 30, CURRENT_ATTEMPT)).thenReturn(1);
        when(rabbit.getObject()).thenReturn(publisher);

        consumer.dispatch();

        InOrder order = inOrder(jobs, publisher);
        order.verify(jobs).claim(waiting, 30, CURRENT_ATTEMPT);
        order.verify(publisher).publish(13, 6, CURRENT_ATTEMPT);
    }

    @Test
    void shouldRecordOnlyTheExtractionFailureCodeForTheCurrentAttempt() {
        Resource approved = resource(6, Resource.STATUS_APPROVED);
        FileInfo file = new FileInfo();
        var failure = new IllegalStateException("不可记录的存储路径");
        when(jobs.find(13L)).thenReturn(new Job(13, 6, null, 1, CURRENT_ATTEMPT));
        when(resources.selectById(13L)).thenReturn(approved);
        when(files.selectNormalById(27L)).thenReturn(file);
        when(extractor.extract(file)).thenThrow(failure);

        assertThatThrownBy(() -> consumer.consume(13, 6, CURRENT_ATTEMPT)).isSameAs(failure);

        verify(jobs).recordFailure(13, 6, GENERATION, CURRENT_ATTEMPT, "EXTRACTION_FAILED");
        verify(jobs, never()).complete(13, 6, GENERATION, CURRENT_ATTEMPT);
        verifyNoInteractions(index);
    }

    @ParameterizedTest
    @ValueSource(ints = {Resource.STATUS_PENDING_REVIEW, Resource.STATUS_OFFLINE, Resource.STATUS_DELETED})
    void shouldDiscardExtractedTextIfResourceChangesDuringExtraction(int nextStatus) {
        Resource initial = resource(6, Resource.STATUS_APPROVED);
        Resource current = resource(7, nextStatus);
        FileInfo file = new FileInfo();
        when(jobs.find(13L)).thenReturn(new Job(13, 6, null, 1, CURRENT_ATTEMPT));
        when(resources.selectById(13L)).thenReturn(initial, current);
        when(files.selectNormalById(27L)).thenReturn(file);
        when(extractor.extract(file)).thenReturn("刚刚失去公开权限的正文");

        consumer.consume(13, 6, CURRENT_ATTEMPT);

        InOrder order = inOrder(resources, extractor);
        order.verify(resources).selectById(13L);
        order.verify(extractor).extract(file);
        order.verify(resources).selectById(13L);
        verifyNoInteractions(index);
        verify(jobs, never()).complete(13, 6, GENERATION, CURRENT_ATTEMPT);
    }

    @ParameterizedTest
    @ValueSource(ints = {Resource.STATUS_PENDING_REVIEW, Resource.STATUS_REJECTED,
            Resource.STATUS_OFFLINE, Resource.STATUS_DELETED})
    void shouldWriteOnlyAnUnpublishedMarkerWithoutExtractingFile(int status) {
        Resource resource = resource(7, status);
        when(jobs.find(13L)).thenReturn(new Job(13, 7, 6L, 1, CURRENT_ATTEMPT));
        when(resources.selectById(13L)).thenReturn(resource);

        consumer.consume(13, 7, CURRENT_ATTEMPT);

        verifyNoInteractions(files, extractor);
        InOrder order = inOrder(index, jobs);
        order.verify(index).write(resource, false, "");
        order.verify(jobs).complete(13, 7, GENERATION, CURRENT_ATTEMPT);
    }

    @ParameterizedTest
    @EnumSource(value = ResourceVisibility.class, names = {"PRIVATE", "TEAM"})
    void shouldNeverExtractOrPublishApprovedNonPublicResources(ResourceVisibility visibility) {
        Resource resource = resource(6, Resource.STATUS_APPROVED);
        resource.setVisibility(visibility);
        when(jobs.find(13L)).thenReturn(new Job(13, 6, null, 1, CURRENT_ATTEMPT));
        when(resources.selectById(13L)).thenReturn(resource);

        consumer.consume(13, 6, CURRENT_ATTEMPT);

        verifyNoInteractions(files, extractor, index);
    }

    @Test
    void shouldPublishCurrentApprovedTextBeforeCompletingItsJob() {
        Resource approved = resource(6, Resource.STATUS_APPROVED);
        FileInfo file = new FileInfo();
        when(jobs.find(13L)).thenReturn(new Job(13, 6, null, 1, CURRENT_ATTEMPT));
        when(resources.selectById(13L)).thenReturn(approved);
        when(files.selectNormalById(27L)).thenReturn(file);
        when(extractor.extract(file)).thenReturn("公开的课程正文");

        consumer.consume(13, 6, CURRENT_ATTEMPT);

        InOrder order = inOrder(extractor, index, jobs);
        order.verify(extractor).extract(file);
        order.verify(index).write(approved, true, "公开的课程正文");
        order.verify(jobs).complete(13, 6, GENERATION, CURRENT_ATTEMPT);
    }

    private static Resource resource(long revision, int status) {
        Resource resource = new Resource();
        resource.setId(13L);
        resource.setFileId(27L);
        resource.setRevision(revision);
        resource.setStatus(status);
        resource.setTitle("应受审核保护的资料");
        return resource;
    }
}

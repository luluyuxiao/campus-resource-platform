package com.john.campus.search;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.john.campus.entity.FileInfo;
import com.john.campus.entity.Resource;
import com.john.campus.mapper.FileInfoMapper;
import com.john.campus.mapper.ResourceMapper;
import com.john.campus.mapper.SearchIndexMapper;
import com.john.campus.mapper.SearchIndexMapper.Job;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;

class SearchIndexJobsTest {
    private final SearchIndexMapper jobs = mock(SearchIndexMapper.class);
    private final ResourceMapper resources = mock(ResourceMapper.class);
    private final FileInfoMapper files = mock(FileInfoMapper.class);
    private final DocumentTextExtractor extractor = mock(DocumentTextExtractor.class);
    private final ElasticsearchIndex index = mock(ElasticsearchIndex.class);
    private final ObjectProvider<SearchIndexRabbit> rabbit = mock();
    private final SearchIndexJobs consumer = new SearchIndexJobs(jobs, resources, files, extractor, index, rabbit,
            mock(SearchIndexGeneration.class));

    @org.junit.jupiter.api.BeforeEach
    void stubGeneration() {
        when(jobs.generation()).thenReturn("search-test-generation");
    }

    @Test
    void shouldIgnoreAnOlderDeliveryAndAnAlreadyAppliedDelivery() {
        when(jobs.find(13L)).thenReturn(new Job(13, 6, 6L, 0));

        consumer.consume(13, 5);
        consumer.consume(13, 6);

        verifyNoInteractions(resources, files, extractor, index);
        verify(jobs, never()).complete(13, 5, "search-test-generation");
        verify(jobs, never()).complete(13, 6, "search-test-generation");
    }

    @ParameterizedTest
    @ValueSource(ints = {Resource.STATUS_PENDING_REVIEW, Resource.STATUS_OFFLINE, Resource.STATUS_DELETED})
    void shouldDiscardExtractedTextIfResourceChangesDuringExtraction(int nextStatus) {
        Resource initial = resource(6, Resource.STATUS_APPROVED);
        Resource current = resource(7, nextStatus);
        FileInfo file = new FileInfo();
        when(jobs.find(13L)).thenReturn(new Job(13, 6, null, 0));
        when(resources.selectById(13L)).thenReturn(initial, current);
        when(files.selectNormalById(27L)).thenReturn(file);
        when(extractor.extract(file)).thenReturn("刚刚失去公开权限的正文");

        consumer.consume(13, 6);

        InOrder order = inOrder(resources, extractor);
        order.verify(resources).selectById(13L);
        order.verify(extractor).extract(file);
        order.verify(resources).selectById(13L);
        verifyNoInteractions(index);
        verify(jobs, never()).complete(13, 6, "search-test-generation");
    }

    @ParameterizedTest
    @ValueSource(ints = {Resource.STATUS_PENDING_REVIEW, Resource.STATUS_REJECTED,
            Resource.STATUS_OFFLINE, Resource.STATUS_DELETED})
    void shouldWriteOnlyAnUnpublishedMarkerWithoutExtractingFile(int status) {
        Resource resource = resource(7, status);
        when(jobs.find(13L)).thenReturn(new Job(13, 7, 6L, 0));
        when(resources.selectById(13L)).thenReturn(resource);

        consumer.consume(13, 7);

        verifyNoInteractions(files, extractor);
        InOrder order = inOrder(index, jobs);
        order.verify(index).write(resource, false, "");
        order.verify(jobs).complete(13, 7, "search-test-generation");
    }

    @Test
    void shouldPublishCurrentApprovedTextBeforeCompletingItsJob() {
        Resource approved = resource(6, Resource.STATUS_APPROVED);
        FileInfo file = new FileInfo();
        when(jobs.find(13L)).thenReturn(new Job(13, 6, null, 0));
        when(resources.selectById(13L)).thenReturn(approved);
        when(files.selectNormalById(27L)).thenReturn(file);
        when(extractor.extract(file)).thenReturn("公开的课程正文");

        consumer.consume(13, 6);

        InOrder order = inOrder(extractor, index, jobs);
        order.verify(extractor).extract(file);
        order.verify(index).write(approved, true, "公开的课程正文");
        order.verify(jobs).complete(13, 6, "search-test-generation");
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

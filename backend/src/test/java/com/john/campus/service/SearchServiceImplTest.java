package com.john.campus.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.john.campus.dto.SearchResourceQueryDTO;
import com.john.campus.dto.HotSearchKeywordRankingQueryDTO;
import com.john.campus.entity.Resource;
import com.john.campus.enums.ResourceVisibility;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.ResourceMapper;
import com.john.campus.search.ElasticsearchIndex;
import com.john.campus.search.ElasticsearchIndex.Hit;
import com.john.campus.service.impl.SearchServiceImpl;
import com.john.campus.service.impl.RankingServiceImpl;
import com.john.campus.vo.SearchResourceVO.Highlight;
import com.john.campus.vo.SearchResourceVO.HighlightPart;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

/** 用共享内存分数验证真实写后读与自然周期隔离，旧桶保留以防止假阳性。 */
class SearchServiceImplTest {
    @Test
    @SuppressWarnings("unchecked")
    void suggestionsShouldTrimDeduplicateAndNeverSplitAUnicodeCharacter() {
        ResourceMapper mapper = mock(ResourceMapper.class);
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        ElasticsearchIndex index = mock(ElasticsearchIndex.class);
        SearchService service = new SearchServiceImpl(mapper, provider, Clock.systemUTC(), index);
        String truncated = "算法" + "甲".repeat(97);
        when(mapper.selectPublicSearchSuggestions("算法%", 20)).thenReturn(List.of(
                truncated + "😀后缀", truncated + "😀其他", "算法课程"));

        assertThat(service.suggestPublicResources("　算法　", 20)).containsExactly(truncated, "算法课程");
        verifyNoInteractions(provider, index);
    }

    @Test
    @SuppressWarnings("unchecked")
    void invalidSuggestionParametersShouldFailBeforeReadingAnyBackend() {
        ResourceMapper mapper = mock(ResourceMapper.class);
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        ElasticsearchIndex index = mock(ElasticsearchIndex.class);
        SearchService service = new SearchServiceImpl(mapper, provider, Clock.systemUTC(), index);

        assertThatThrownBy(() -> service.suggestPublicResources(null, 10)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.suggestPublicResources("😀", 10)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.suggestPublicResources("😀".repeat(51), 10))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.suggestPublicResources("算法", 0)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.suggestPublicResources("算法", 21)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(mapper, provider, index);
    }

    @Test
    @SuppressWarnings("unchecked")
    void fullTextShouldFilterCurrentVisibilityStatusAndRevisionBeforeCountingAndPaginating() {
        ResourceMapper mapper = mock(ResourceMapper.class);
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        ElasticsearchIndex index = mock(ElasticsearchIndex.class);
        SearchService service = new SearchServiceImpl(mapper, provider, Clock.systemUTC(), index);
        List<Highlight> firstHighlight = bodyHighlight("第一份公开资料");
        List<Highlight> secondHighlight = bodyHighlight("第二份公开资料");
        when(index.search("算法", null, null, null, null)).thenReturn(List.of(
                new Hit(31, 2, bodyHighlight("待审核正文")),
                new Hit(11, 3, firstHighlight),
                new Hit(41, 2, bodyHighlight("修改前的旧正文")),
                new Hit(51, 1, bodyHighlight("已不存在资料的正文")),
                new Hit(21, 4, secondHighlight),
                new Hit(61, 5, bodyHighlight("下架正文")),
                new Hit(71, 2, bodyHighlight("已删除正文")),
                new Hit(81, 1, bodyHighlight("个人私有正文")),
                new Hit(91, 1, bodyHighlight("团队私有正文"))));
        Resource privateResource = searchableResource(81, 1, Resource.STATUS_APPROVED);
        privateResource.setVisibility(ResourceVisibility.PRIVATE);
        Resource teamResource = searchableResource(91, 1, Resource.STATUS_APPROVED);
        teamResource.setVisibility(ResourceVisibility.TEAM);
        teamResource.setTeamId(17L);
        when(mapper.selectByIds(List.of(31L, 11L, 41L, 51L, 21L, 61L, 71L, 81L, 91L))).thenReturn(List.of(
                privateResource,
                teamResource,
                searchableResource(71, 2, Resource.STATUS_DELETED),
                searchableResource(21, 4, Resource.STATUS_APPROVED),
                searchableResource(61, 5, Resource.STATUS_OFFLINE),
                searchableResource(31, 2, Resource.STATUS_PENDING_REVIEW),
                searchableResource(41, 3, Resource.STATUS_APPROVED),
                searchableResource(11, 3, Resource.STATUS_APPROVED)));

        SearchResourceQueryDTO query = new SearchResourceQueryDTO();
        query.setKeyword(" 算法 ");
        query.setSortBy("relevance");
        query.setPageSize(1);
        var firstPage = service.searchResources(query);
        query.setPageNo(2);
        var secondPage = service.searchResources(query);
        query.setPageNo(3);
        var exhaustedPage = service.searchResources(query);

        assertThat(firstPage.total()).isEqualTo(2);
        assertThat(firstPage.records()).singleElement().satisfies(resource -> {
            assertThat(resource.resourceId()).isEqualTo(11L);
            assertThat(resource.highlights()).isEqualTo(firstHighlight);
        });
        assertThat(secondPage.total()).isEqualTo(2);
        assertThat(secondPage.records()).singleElement().satisfies(resource -> {
            assertThat(resource.resourceId()).isEqualTo(21L);
            assertThat(resource.highlights()).isEqualTo(secondHighlight);
        });
        assertThat(exhaustedPage.total()).isEqualTo(2);
        assertThat(exhaustedPage.records()).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void fullTextFailureShouldUseApprovedDatabaseSearchWithoutIndexHighlights() {
        ResourceMapper mapper = mock(ResourceMapper.class);
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        ElasticsearchIndex index = mock(ElasticsearchIndex.class);
        SearchService service = new SearchServiceImpl(mapper, provider, Clock.systemUTC(), index);
        when(index.search("算法", null, null, null, null)).thenThrow(new IllegalStateException("index unavailable"));
        when(mapper.countApprovedResources("算法", null, null, null, null)).thenReturn(1L);
        when(mapper.searchApprovedResources(eq("算法"), isNull(), isNull(), isNull(), isNull(),
                anyString(), anyString(), eq(0), anyInt())).thenReturn(List.of(
                        searchableResource(11, 3, Resource.STATUS_APPROVED)));
        SearchResourceQueryDTO query = new SearchResourceQueryDTO();
        query.setKeyword("算法");

        var result = service.searchResources(query);

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.records()).singleElement().satisfies(resource -> {
            assertThat(resource.resourceId()).isEqualTo(11L);
            assertThat(resource.highlights()).isEmpty();
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchAndRankingShouldKeepOldScoresOutsideNewPeriods() {
        ResourceMapper mapper = mock(ResourceMapper.class);
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ZSetOperations<String, String> zset = mock(ZSetOperations.class);
        when(provider.getIfAvailable()).thenReturn(redis);
        when(redis.opsForZSet()).thenReturn(zset);
        Clock clock = mock(Clock.class);
        Map<String, Map<String, Double>> scores = new HashMap<>();
        Map<String, Date> expiry = new HashMap<>();
        when(zset.incrementScore(anyString(), anyString(), anyDouble())).thenAnswer(call ->
                scores.computeIfAbsent(call.getArgument(0), key -> new HashMap<>())
                        .merge(call.getArgument(1), call.getArgument(2), Double::sum));
        when(redis.expireAt(anyString(), any(Date.class))).thenAnswer(call -> {
            expiry.put(call.getArgument(0), call.getArgument(1));
            return true;
        });
        when(zset.reverseRangeWithScores(anyString(), anyLong(), anyLong())).thenAnswer(call -> {
            Set<ZSetOperations.TypedTuple<String>> result = new LinkedHashSet<>();
            scores.getOrDefault(call.getArgument(0), Map.of()).forEach((word, count) -> result.add(new DefaultTypedTuple<>(word, count)));
            return result;
        });
        SearchService search = new SearchServiceImpl(mapper, provider, clock);
        RankingService ranking = new RankingServiceImpl(mapper, provider, null, clock);
        SearchResourceQueryDTO query = new SearchResourceQueryDTO();
        query.setKeyword(" Java ");
        when(clock.instant()).thenReturn(Instant.parse("2026-02-01T15:59:59Z"));
        search.searchResources(query);
        search.searchResources(query);
        assertThat(scores.get("crp:rank:search:keyword:daily:2026-02-01")).containsEntry("Java", 2D);
        assertThat(expiry.get("crp:rank:search:keyword:daily:2026-02-01"))
                .isEqualTo(Date.from(Instant.parse("2026-02-03T16:00:00Z")));
        // 周日跨周一：读取新日桶、新周桶时不能看到仍存在的旧桶分数。
        when(clock.instant()).thenReturn(Instant.parse("2026-02-01T16:00:00Z"));
        for (String period : List.of("daily", "weekly")) {
            HotSearchKeywordRankingQueryDTO read = new HotSearchKeywordRankingQueryDTO();
            read.setPeriod(period);
            assertThat(ranking.listHotSearchKeywords(read)).isEmpty();
        }
        search.searchResources(query);
        assertThat(scores.get("crp:rank:search:keyword:weekly:2026-02-02")).containsEntry("Java", 1D);
        when(clock.instant()).thenReturn(Instant.parse("2026-02-28T16:00:00Z"));
        HotSearchKeywordRankingQueryDTO read = new HotSearchKeywordRankingQueryDTO();
        read.setPeriod("monthly");
        assertThat(ranking.listHotSearchKeywords(read)).isEmpty();
        search.searchResources(query);
        assertThat(ranking.listHotSearchKeywords(read).get(0).searchCount()).isEqualTo(1L);
        assertThat(scores.get("crp:rank:search:keyword:monthly:2026-02")).containsEntry("Java", 3D);
    }

    @Test
    @SuppressWarnings("unchecked")
    void keywordRecordingShouldSampleOnceAndTolerateRedisFailure() {
        ResourceMapper mapper = mock(ResourceMapper.class);
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ZSetOperations<String, String> zset = mock(ZSetOperations.class);
        when(provider.getIfAvailable()).thenReturn(redis);
        when(redis.opsForZSet()).thenReturn(zset);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(Instant.parse("2026-11-08T15:59:59Z"), Instant.parse("2026-11-08T16:00:01Z"));
        SearchService service = new SearchServiceImpl(mapper, provider, clock);
        SearchResourceQueryDTO query = new SearchResourceQueryDTO();
        query.setKeyword("Java");
        assertThat(service.searchResources(query).total()).isZero();
        verify(clock).instant();
        verify(zset).incrementScore("crp:rank:search:keyword:daily:2026-11-08", "Java", 1D);
        verify(zset).incrementScore("crp:rank:search:keyword:weekly:2026-11-02", "Java", 1D);
        when(zset.incrementScore(anyString(), anyString(), anyDouble())).thenThrow(new RuntimeException("redis unavailable"));
        assertThat(service.searchResources(query).total()).isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void blankKeywordShouldSkipRedisAndClock() {
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        Clock clock = mock(Clock.class);
        SearchService service = new SearchServiceImpl(mock(ResourceMapper.class), provider, clock);
        SearchResourceQueryDTO query = new SearchResourceQueryDTO();
        query.setKeyword("   ");
        assertThat(service.searchResources(query).records()).isEmpty();
        verifyNoInteractions(provider, clock);
    }

    private static List<Highlight> bodyHighlight(String text) {
        return List.of(new Highlight("body", List.of(new HighlightPart(text, true))));
    }

    private static Resource searchableResource(long id, long revision, int status) {
        Resource resource = new Resource();
        resource.setId(id);
        resource.setRevision(revision);
        resource.setStatus(status);
        return resource;
    }
}

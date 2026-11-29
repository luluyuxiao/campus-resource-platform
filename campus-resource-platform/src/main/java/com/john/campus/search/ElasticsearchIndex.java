package com.john.campus.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.john.campus.entity.Resource;
import com.john.campus.vo.SearchResourceVO.Highlight;
import com.john.campus.vo.SearchResourceVO.HighlightPart;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Component
@ConditionalOnProperty(name = "app.full-text.enabled", havingValue = "true")
public class ElasticsearchIndex {
    static final int CANDIDATE_LIMIT = 500;
    private static final String MAPPING = readMapping();

    public record Hit(long id, long revision, List<Highlight> highlights) {}

    private final RestClient client;
    private final String index;
    private final String concreteIndex;
    private volatile boolean ready;

    public ElasticsearchIndex(@Value("${app.full-text.elasticsearch-url}") String url,
            @Value("${app.full-text.index}") String index, @Value("${app.full-text.elasticsearch-api-key:}") String key,
            @Value("${app.full-text.elasticsearch-username:elastic}") String user,
            @Value("${app.full-text.elasticsearch-password:}") String password) {
        if (!index.matches("[a-z][a-z0-9_-]{1,80}")) throw new IllegalArgumentException("全文索引名称无效");
        SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(1500);
        requests.setReadTimeout(4000);
        RestClient.Builder builder = RestClient.builder().baseUrl(url).requestFactory(requests);
        if (!key.isBlank()) builder.defaultHeader("Authorization", "ApiKey " + key);
        else if (!password.isBlank()) builder.defaultHeaders(headers -> headers.setBasicAuth(user, password));
        this.client = builder.build();
        this.index = index;
        this.concreteIndex = index + "-data";
    }

    void write(Resource resource, boolean published, String body) {
        ensureIndex();
        Map<String, ?> document = published
                ? Map.ofEntries(Map.entry("resource_id", resource.getId()), Map.entry("revision", resource.getRevision()),
                        Map.entry("published", true), Map.entry("title", text(resource.getTitle())),
                        Map.entry("description", text(resource.getDescription())),
                        Map.entry("course", text(resource.getCourseName())),
                        Map.entry("course_filter", text(resource.getCourseName()).toLowerCase(Locale.ROOT)),
                        Map.entry("tags", text(resource.getTags())), Map.entry("tag_values", tagValues(resource.getTags())),
                        Map.entry("body", body), Map.entry("category_id", resource.getCategoryId()),
                        Map.entry("resource_type", resource.getResourceType()))
                : Map.of("resource_id", resource.getId(), "revision", resource.getRevision(), "published", false);
        try {
            client.put().uri(builder -> builder.pathSegment(index, "_doc", resource.getId().toString())
                            .queryParam("require_alias", true)
                            .queryParam("version_type", "external").queryParam("version", resource.getRevision() + 1)
                            .queryParam("refresh", "wait_for").build())
                    .contentType(MediaType.APPLICATION_JSON).body(document).retrieve().toBodilessEntity();
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode() != HttpStatus.CONFLICT) throw ex;
            // external 版本冲突说明该版本或更新版本已被应用，晚到的内容不会改写墓碑。
        }
    }

    public List<Hit> search(String keyword, Long categoryId, Integer resourceType, String courseName, String tag) {
        ensureIndex();
        List<Map<String, ?>> filters = new ArrayList<>();
        filters.add(Map.of("term", Map.of("published", true)));
        if (categoryId != null) filters.add(Map.of("term", Map.of("category_id", categoryId)));
        if (resourceType != null) filters.add(Map.of("term", Map.of("resource_type", resourceType)));
        if (courseName != null) {
            String literal = courseName.toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?");
            filters.add(Map.of("wildcard", Map.of("course_filter", "*" + literal + "*")));
        }
        if (tag != null) filters.add(Map.of("term", Map.of("tag_values", tag.toLowerCase(Locale.ROOT))));
        String marker = UUID.randomUUID().toString();
        String open = ":" + marker + ":";
        String close = ":/" + marker + ":";
        Map<String, ?> query = Map.of(
                "size", CANDIDATE_LIMIT, "track_total_hits", false, "timeout", "1500ms",
                "_source", List.of("resource_id", "revision"),
                "sort", List.of("_score", Map.of("resource_id", "desc")),
                "query", Map.of("bool", Map.of("filter", filters, "must", List.of(
                        Map.of("multi_match", Map.of("query", keyword,
                                "fields", List.of("title^5", "tags^3", "course^2", "description", "body"),
                                "operator", "and"))))),
                "highlight", Map.of("pre_tags", List.of(open), "post_tags", List.of(close),
                        "number_of_fragments", 1, "fragment_size", 110,
                        "fields", Map.of("title", Map.of(), "description", Map.of(), "body", Map.of())));
        JsonNode result = client.post().uri(builder -> builder.pathSegment(index, "_search")
                        .queryParam("allow_partial_search_results", "false").build())
                .contentType(MediaType.APPLICATION_JSON).body(query).retrieve().body(JsonNode.class);
        if (result == null || result.path("timed_out").asBoolean() || !result.path("hits").path("hits").isArray()) {
            throw new IllegalStateException("全文检索响应不完整");
        }
        List<Hit> hits = new ArrayList<>();
        for (JsonNode hit : result.path("hits").path("hits")) {
            JsonNode source = hit.path("_source");
            long id = source.path("resource_id").asLong(-1);
            long revision = source.path("revision").asLong(-1);
            if (id > 0 && revision >= 0) {
                List<Highlight> snippets = new ArrayList<>();
                for (String field : List.of("title", "description", "body")) {
                    JsonNode fragment = hit.path("highlight").path(field).path(0);
                    if (fragment.isTextual()) {
                        snippets.add(new Highlight(field, split(fragment.asText(), open, close)));
                    }
                }
                hits.add(new Hit(id, revision, List.copyOf(snippets)));
            }
        }
        return hits;
    }

    String indexUuid() {
        try {
            return readUuid();
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode() != HttpStatus.NOT_FOUND) throw ex;
            resetReady();
            return readUuid();
        }
    }

    private String readUuid() {
        ensureIndex();
        JsonNode response = client.get().uri(builder -> builder.pathSegment(index, "_settings")
                        .queryParam("filter_path", "*.settings.index.uuid").build())
                .retrieve().body(JsonNode.class);
        String uuid = response == null ? ""
                : response.path(concreteIndex).path("settings").path("index").path("uuid").asText("");
        if (uuid.isBlank()) throw new IllegalStateException("全文索引 UUID 缺失");
        return uuid;
    }

    private synchronized void resetReady() {
        ready = false;
    }

    private synchronized void ensureIndex() {
        if (ready) return;
        try {
            requireAlias();
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode() != HttpStatus.NOT_FOUND) throw ex;
            try {
                String definition = "{\"aliases\":{\"" + index + "\":{\"is_write_index\":true}}," + MAPPING.strip().substring(1);
                client.put().uri(builder -> builder.pathSegment(concreteIndex).build())
                        .contentType(MediaType.APPLICATION_JSON).body(definition).retrieve().toBodilessEntity();
            } catch (RestClientResponseException createFailure) {
                if (!createFailure.getResponseBodyAsString().contains("resource_already_exists_exception")) {
                    throw createFailure;
                }
                requireAlias();
            }
        }
        ready = true;
    }

    private void requireAlias() {
        client.head().uri(builder -> builder.pathSegment(concreteIndex, "_alias", index).build())
                .retrieve().toBodilessEntity();
    }

    static List<HighlightPart> split(String fragment, String open, String close) {
        List<HighlightPart> parts = new ArrayList<>();
        int position = 0;
        while (position < fragment.length()) {
            int start = fragment.indexOf(open, position);
            int end = start < 0 ? -1 : fragment.indexOf(close, start + open.length());
            if (end < 0) {
                parts.add(new HighlightPart(fragment.substring(position), false));
                break;
            }
            if (start > position) parts.add(new HighlightPart(fragment.substring(position, start), false));
            parts.add(new HighlightPart(fragment.substring(start + open.length(), end), true));
            position = end + close.length();
        }
        return List.copyOf(parts);
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private static List<String> tagValues(String tags) {
        return Arrays.stream(text(tags).split(",")).map(String::strip)
                .filter(tag -> !tag.isEmpty()).map(tag -> tag.toLowerCase(Locale.ROOT)).toList();
    }

    private static String readMapping() {
        try {
            return new ClassPathResource("search/full-text-mapping.json").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}

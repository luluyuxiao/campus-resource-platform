package com.john.campus.search;

import com.john.campus.entity.Resource;
import com.john.campus.mapper.ResourceMapper;
import com.john.campus.mapper.SearchIndexMapper;
import com.john.campus.mapper.SearchIndexMapper.Backlog;
import com.john.campus.mapper.SearchIndexMapper.OperationJob;
import com.john.campus.mapper.SearchIndexMapper.Probe;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SearchIndexOperations {
    public record Overview(boolean enabled, Backlog backlog, Probe elasticsearchProbe, List<OperationJob> jobs) {}

    private final SearchIndexMapper jobs;
    private final ResourceMapper resources;
    private final boolean enabled;

    public SearchIndexOperations(SearchIndexMapper jobs, ResourceMapper resources,
                                 @Value("${app.full-text.enabled:false}") boolean enabled) {
        this.jobs = jobs;
        this.resources = resources;
        this.enabled = enabled;
    }

    @Transactional(readOnly = true)
    public Overview overview(Long resourceId, int limit) {
        if (!enabled) return new Overview(false, new Backlog(0, 0, 0), null, List.of());
        return new Overview(true, resourceId == null ? jobs.backlog() : null, jobs.probe(),
                jobs.operationJobs(resourceId, limit));
    }

    @Transactional
    public boolean retry(long resourceId, long revision, String token, long actor) {
        if (!enabled) return false;
        // 生命周期修改也是先锁资料、再写索引任务。资料新版本不能被旧页面补偿。
        Resource resource = resources.selectByIdForUpdate(resourceId);
        return resource != null && resource.isPublicScope() && Objects.equals(resource.getRevision(), revision)
                && jobs.expedite(resourceId, revision, token, actor) == 1;
    }
}

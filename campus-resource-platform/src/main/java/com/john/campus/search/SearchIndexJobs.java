package com.john.campus.search;

import com.john.campus.entity.FileInfo;
import com.john.campus.entity.Resource;
import com.john.campus.mapper.FileInfoMapper;
import com.john.campus.mapper.ResourceMapper;
import com.john.campus.mapper.SearchIndexMapper;
import com.john.campus.mapper.SearchIndexMapper.Job;
import com.john.campus.mapper.SearchIndexMapper.Version;
import jakarta.annotation.PostConstruct;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "app.full-text.enabled", havingValue = "true")
public class SearchIndexJobs {
    private static final Logger log = LoggerFactory.getLogger(SearchIndexJobs.class);
    private final SearchIndexMapper jobs;
    private final ResourceMapper resources;
    private final FileInfoMapper files;
    private final DocumentTextExtractor extractor;
    private final ElasticsearchIndex index;
    private final ObjectProvider<SearchIndexRabbit> rabbit;
    private final SearchIndexGeneration generation;
    private long backfillCursor;
    private boolean backfillComplete;

    public SearchIndexJobs(SearchIndexMapper jobs, ResourceMapper resources, FileInfoMapper files,
                           DocumentTextExtractor extractor, ElasticsearchIndex index, ObjectProvider<SearchIndexRabbit> rabbit,
                           SearchIndexGeneration generation) {
        this.jobs = jobs;
        this.resources = resources;
        this.files = files;
        this.extractor = extractor;
        this.index = index;
        this.rabbit = rabbit;
        this.generation = generation;
    }

    @PostConstruct
    void requireMigration() {
        jobs.find(0);
        jobs.generation();
    }

    /** 由资料状态更新事务调用，版本与资料一同提交。 */
    public void enqueue(long id, long revision) {
        jobs.enqueue(id, revision);
    }

    @Scheduled(fixedDelayString = "${app.full-text.relay-delay-ms:2500}", scheduler = "fullTextScheduler")
    void dispatch() {
        String previousUuid = jobs.generation();
        String uuid = index.indexUuid();
        if (!uuid.equals(previousUuid)) generation.reconcile(previousUuid, uuid);
        backfill();
        for (Job job : jobs.due()) {
            if (Thread.currentThread().isInterrupted()) return;
            int delay = Math.min(300, 15 << Math.min(job.attempts(), 5));
            if (jobs.claim(job, delay) == 0) continue;
            try {
                rabbit.getObject().publish(job.resourceId(), job.revision());
            } catch (RuntimeException ex) {
                log.warn("索引任务等待重投: resourceId={}, revision={}, cause={}",
                        job.resourceId(), job.revision(), ex.getClass().getSimpleName());
            }
        }
    }

    private void backfill() {
        if (backfillComplete) return;
        List<Version> versions = jobs.scanResources(backfillCursor, 200);
        for (Version version : versions) {
            enqueue(version.resourceId(), version.revision());
            backfillCursor = version.resourceId();
        }
        backfillComplete = versions.size() < 200;
    }

    void consume(long id, long revision) {
        String uuid = jobs.generation();
        if (uuid == null) return;
        Job job = jobs.find(id);
        if (job == null || job.revision() != revision || Objects.equals(job.indexedRevision(), revision)) return;
        Resource resource = resources.selectById(id);
        if (!matches(resource, revision)) return;
        boolean published = resource.isApproved();
        String body = "";
        if (published) {
            FileInfo file = files.selectNormalById(resource.getFileId());
            if (file == null) throw new IllegalStateException("资料文件暂不可用");
            body = extractor.extract(file);
            // 解析期间可编辑、下架或删除。即使第二次检查和发布间再变化，查询仍校验 MySQL 版本。
            Resource current = resources.selectById(id);
            if (!matches(current, revision) || !current.isApproved()) return;
        }
        index.write(resource, published, body);
        jobs.complete(id, revision, uuid);
    }

    private static boolean matches(Resource resource, long revision) {
        return resource != null && Objects.equals(resource.getRevision(), revision);
    }
}

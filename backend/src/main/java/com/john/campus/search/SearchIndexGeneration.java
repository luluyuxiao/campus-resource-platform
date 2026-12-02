package com.john.campus.search;

import com.john.campus.mapper.SearchIndexMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = "app.full-text.enabled", havingValue = "true")
public class SearchIndexGeneration {
    private final SearchIndexMapper jobs;

    public SearchIndexGeneration(SearchIndexMapper jobs) {
        this.jobs = jobs;
    }

    @Transactional
    public void reconcile(String expected, String uuid) {
        if (jobs.changeGeneration(expected, uuid) == 1) jobs.requeueAll();
    }
}

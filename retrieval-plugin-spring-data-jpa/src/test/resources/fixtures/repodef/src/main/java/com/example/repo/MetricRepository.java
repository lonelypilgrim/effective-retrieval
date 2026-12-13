package com.example.repo;
import com.example.model.Metric;
import org.springframework.data.repository.RepositoryDefinition;
@RepositoryDefinition(domainClass = Metric.class, idClass = Long.class)
public interface MetricRepository {
    Metric findByLabel(String label);
}

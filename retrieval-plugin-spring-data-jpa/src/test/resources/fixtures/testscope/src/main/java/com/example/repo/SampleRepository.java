package com.example.repo;
import com.example.model.Sample;
import org.springframework.data.jpa.repository.JpaRepository;
public interface SampleRepository extends JpaRepository<Sample, Long> {}

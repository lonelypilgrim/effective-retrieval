package com.example.repo;
import com.example.model.Sample;
import org.springframework.data.jpa.repository.JpaRepository;
public interface TestFixtureRepository extends JpaRepository<Sample, Long> {}

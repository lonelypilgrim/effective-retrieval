package com.example.repo;
import java.util.Map;
import org.springframework.data.jpa.repository.JpaRepository;
public interface NestedRepository extends JpaRepository<Map<String, Foo>, Long> {}

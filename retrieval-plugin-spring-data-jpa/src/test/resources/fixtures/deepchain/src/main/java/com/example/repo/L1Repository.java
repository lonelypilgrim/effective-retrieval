package com.example.repo;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.NoRepositoryBean;
@NoRepositoryBean
public interface L1Repository<T, ID> extends JpaRepository<T, ID> {}

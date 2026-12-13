package com.example.repo;
import org.springframework.data.repository.NoRepositoryBean;
@NoRepositoryBean
public interface L2Repository<T, ID> extends L1Repository<T, ID> {}

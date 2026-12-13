package com.example.repo;
import com.example.model.Foo;
import org.springframework.stereotype.Repository;
public interface StereotypeOnlyRepository extends Repository<Foo, Long> {}

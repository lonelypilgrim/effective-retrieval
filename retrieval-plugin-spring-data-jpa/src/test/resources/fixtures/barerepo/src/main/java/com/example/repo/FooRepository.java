package com.example.repo;
import com.example.model.Foo;
import org.springframework.data.repository.Repository;
public interface FooRepository extends Repository<Foo, Long> {
    Foo findByLabel(String label);
}

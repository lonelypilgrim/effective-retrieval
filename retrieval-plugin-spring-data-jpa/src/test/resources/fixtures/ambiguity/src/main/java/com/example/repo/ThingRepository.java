package com.example.repo;
import com.example.model.Thing;
import com.other.model.Thing;
import org.springframework.data.jpa.repository.JpaRepository;
public interface ThingRepository extends JpaRepository<Thing, Long> {}

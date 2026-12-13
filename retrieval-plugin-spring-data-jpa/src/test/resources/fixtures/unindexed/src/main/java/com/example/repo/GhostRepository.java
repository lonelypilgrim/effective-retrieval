package com.example.repo;
import com.example.model.Ghost;
import org.springframework.data.jpa.repository.JpaRepository;
public interface GhostRepository extends JpaRepository<Ghost, Long> {
    Ghost findByTag(String tag);
}

package com.example.repo;
import com.example.model.*;
import org.springframework.data.jpa.repository.JpaRepository;
public interface GadgetRepository extends JpaRepository<Gadget, Long> {}

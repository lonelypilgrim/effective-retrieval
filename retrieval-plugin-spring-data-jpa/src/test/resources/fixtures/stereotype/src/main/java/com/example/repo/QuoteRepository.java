package com.example.repo;
import com.example.model.Quote;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
@Repository
public interface QuoteRepository extends JpaRepository<Quote, Long> {
    Quote findByText(String text);
}

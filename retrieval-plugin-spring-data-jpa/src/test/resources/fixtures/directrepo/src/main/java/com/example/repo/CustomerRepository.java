package com.example.repo;
import com.example.model.Customer;
import org.springframework.data.repository.Repository;
public interface CustomerRepository extends Repository<Customer, Long> {}

package com.acme;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

// Source declares the jakarta band for com.acme.Order...
@Entity
@Table(name = "orders")
public class Order {
    private Long id;
}

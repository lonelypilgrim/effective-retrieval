package com.acme;

import javax.persistence.Entity;
import javax.persistence.Table;

@Entity
@Table(name = "patient")
public class Patient {
    private Long id;
}

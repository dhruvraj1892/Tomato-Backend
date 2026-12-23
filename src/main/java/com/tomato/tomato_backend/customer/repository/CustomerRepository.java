package com.tomato.tomato_backend.customer.repository;

import com.tomato.tomato_backend.customer.entity.Customer;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CustomerRepository extends JpaRepository<Customer, UUID> {
}

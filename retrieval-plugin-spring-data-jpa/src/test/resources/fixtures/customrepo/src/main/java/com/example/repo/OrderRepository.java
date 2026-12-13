package com.example.repo;
import com.example.base.BaseRepository;
import com.example.model.Order;
public interface OrderRepository extends BaseRepository<Order, Long> {
    Order findByCode(String code);
}

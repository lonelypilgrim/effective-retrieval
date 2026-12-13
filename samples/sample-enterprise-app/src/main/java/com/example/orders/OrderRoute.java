package com.example.orders;

// route GET /orders/{id}
public class OrderRoute {
    private final OrderService orderService = new OrderService(new OrderDao());

    public String getOrder(String id) {
        return orderService.loadOrder(id);
    }
}

package com.example.orders;

public class OrderController {
    private final OrderServiceImpl orderService;

    public OrderController(OrderServiceImpl orderService) {
        this.orderService = orderService;
    }

    public String showOrder(String id) {
        return orderService.loadOrder(id);
    }
}

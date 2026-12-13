package com.example.orders;

// bean orderService
public class OrderService {
    private final OrderDao orderDao;

    public OrderService(OrderDao orderDao) {
        this.orderDao = orderDao;
    }

    public String loadOrder(String id) {
        return orderDao.findOrder(id);
    }
}
